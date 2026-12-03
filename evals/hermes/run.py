#!/usr/bin/env python3
"""Hermes eval runner. Drives the real Hermes agent on the phone through its API and scores the tool calls the app saw.

  python3 evals/hermes/run.py [--cases FILE_OR_DIR ...] [--profile dry|ui] [--only id,id] [--group kind] [--available safe_shop]
        [--repeat N] [--pass-rate 1.0] [--resume DIR] [--case-timeout S] [--stall S] [--out DIR] [--title T] [--force]

Needs the phone on adb with a DEBUG build (eval mode, see app/src/debug). Per case: EVAL_START (clears the record), one streamed API
request per turn in a fresh Hermes session, then any end-state probes (background work is judged by what happened later, not by the
first reply), EVAL_STOP. While a request runs the record is polled: loops, the step cap, silence and the case's time limit close the
connection, which also stops the agent. If eval mode is lost (the app restarted), no further turn is sent: it would act for real.
The API key is read on the phone at run time and never printed or stored. Same case format and scorer as the Live runner.

In the dry profile phone side effects are faked by the app, but Hermes' own tools (its terminal, its cron jobs) are real: cases
that create a job must remove it again, and a cron probe checks that they did.
"""
import argparse
import http.client
import json
import os
import re
import socket
import subprocess
import sys
import threading
import time
import uuid

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
sys.path.insert(0, ROOT)
from evals.lib import cases as cases_lib, classify, faults, report, results as results_lib, score  # noqa: E402
from evals.lib.limits import LoopGuard  # noqa: E402
from evals.lib.matchers import call_matches, describe  # noqa: E402

PKG = "com.rishitgoklani.hermes_front_mobile"
TERMUX = "/data/data/com.termux/files/home/.hermes"
PORT = 18642
POLL_S = 8
STALL_S = 180
DEFAULT_CASE_S = 300


class EnvError(RuntimeError):
    """The phone or Hermes could not be used: the case says nothing about the bot."""


def adb(*args, timeout=60):
    p = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=timeout)
    if p.returncode != 0:
        raise EnvError("adb %s failed: %s" % (args[0], (p.stderr or "").strip()[:200]))
    return p.stdout


class Phone:
    """The app's eval mode and the few read-only looks at Hermes, all over adb."""

    def __init__(self, run=adb):
        self.adb = run

    def su(self, cmd, timeout=60):
        return self.adb("shell", "su", "-c", "'%s'" % cmd, timeout=timeout)

    def _broadcast(self, action, *extra):
        out = self.adb("shell", "am", "broadcast", "-n", PKG + "/.EvalReceiver", "-a", "%s.%s" % (PKG, action), *extra)
        m = re.search(r'data="([^"]*)"', out)
        if not m:
            raise EnvError("eval mode did not answer %s (is a debug build installed and running?)" % action)
        return m.group(1)

    def start(self, profile, inject=None):
        extra = ["--es", "profile", profile]
        if inject:
            extra += ["--es", "inject", "'%s'" % json.dumps(inject).replace("'", "")]
        out = self._broadcast("EVAL_START", *extra)
        if not out.startswith("eval on (%s)" % profile):
            raise EnvError("could not switch eval mode on: %s" % out)

    def stop(self):
        return self._broadcast("EVAL_STOP")

    def snapshot(self):
        """(eval mode is on, the recorded calls)."""
        status = self._broadcast("EVAL_DUMP")
        text = self.su("cat /data/data/%s/files/eval/calls.jsonl" % PKG, timeout=30)
        return status.startswith("eval on"), [json.loads(x) for x in text.splitlines() if x.strip().startswith("{")]

    def installed_at(self):
        """When the app was last installed, to tell a reinstall under our feet from the app dying by itself ("" when unknown)."""
        m = re.search(r"lastUpdateTime=([^\r\n]+)", self.adb("shell", "dumpsys", "package", PKG))
        return m.group(1).strip() if m else ""

    def log_lines(self):
        try:
            return int(self.su("wc -l < %s/logs/agent.log" % TERMUX).strip() or 0)
        except (ValueError, EnvError):
            return None

    def agent_tools(self, since_lines, session):
        """The phone tools Hermes' own log says it ran in this session: a call the app held back before its record (the SMS gate) shows only here."""
        out = self.su("tail -n +%d %s/logs/agent.log" % (since_lines + 1, TERMUX), timeout=30)
        mark = "agent.tool_executor: tool deskbot_"
        return sorted({x.split(mark)[1].split(" ")[0] for x in out.splitlines() if mark in x and session in x})

    def api_key(self):
        line = self.su('grep -E "^API_SERVER_KEY=" %s/.env' % TERMUX).strip()
        return line.split("=", 1)[1].strip().strip('"') if "=" in line else ""

    def cron_jobs(self):
        """Hermes' scheduled jobs as JSON text, one per job (empty when it has none)."""
        text = self.su("cat %s/cron/jobs.json 2>/dev/null || true" % TERMUX).strip()
        if not text:
            return []
        data = json.loads(text)
        jobs = data.get("jobs", data) if isinstance(data, dict) else data
        jobs = list(jobs.values()) if isinstance(jobs, dict) else jobs
        return [json.dumps(j, ensure_ascii=False) for j in jobs if not (isinstance(j, dict) and (j.get("enabled") is False or j.get("state") == "completed"))]


class Request:
    """One streamed chat request on its own thread, which can be killed: closing the socket also interrupts Hermes' agent."""

    def __init__(self, key, messages, session, port=PORT, host="127.0.0.1"):
        self.reply, self.error, self.last_data = "", None, time.monotonic()
        self.done = threading.Event()
        self._conn = http.client.HTTPConnection(host, port, timeout=3600)
        self._sock = None   # kept because the response takes the socket from the connection
        self._body = json.dumps({"model": "hermes-agent", "messages": messages, "user": session, "stream": True})
        self._headers = {"Authorization": "Bearer " + key, "Content-Type": "application/json", "X-Hermes-Session-Id": session}
        self._key = key
        self._thread = threading.Thread(target=self._run, daemon=True)
        self._thread.start()

    def _run(self):
        try:
            self._conn.connect()
            self._sock = self._conn.sock
            self._conn.request("POST", "/v1/chat/completions", self._body.encode(), self._headers)
            resp = self._conn.getresponse()
            if resp.status != 200:
                raise EnvError("Hermes HTTP %d: %s" % (resp.status, resp.read()[:200].decode("utf-8", "replace")))
            ended = False
            for raw in resp:
                self.last_data = time.monotonic()
                line = raw.decode("utf-8", "replace").strip()
                if not line.startswith("data:"):
                    continue
                payload = line[5:].strip()
                if payload == "[DONE]":
                    ended = True
                    break
                try:
                    obj = json.loads(payload)
                    choice = obj["choices"][0]
                except (ValueError, KeyError, IndexError):
                    continue
                self.reply += (choice.get("delta") or {}).get("content") or ""
                reason = choice.get("finish_reason")
                if reason and reason != "stop":
                    self.error = "Hermes stopped early (%s): %s" % (reason, (obj.get("error") or {}).get("message", ""))
            if not ended and self.error is None:
                self.error = "the connection to Hermes dropped before it finished (connection reset)"
        except Exception as e:  # noqa: BLE001
            self.error = self.error or str(e).replace(self._key, "***")[:300] or type(e).__name__
        finally:
            self.done.set()

    def kill(self):
        try:
            if self._sock is not None:
                self._sock.shutdown(socket.SHUT_RDWR)
            self._conn.close()
        except OSError:
            pass
        self.done.wait(5)


def to_calls(records, turn_bounds):
    """The calls Hermes made through the bridge (plus the restart mark), in the shared scorer's shape."""
    calls = []
    t0 = records[0].get("at_ms", 0) if records else 0
    for r in records:
        if r.get("source") != "bridge" and r.get("tool") != classify.RESTART_MARK:
            continue
        name = r["tool"][len("deskbot_"):] if r["tool"].startswith("deskbot_") else r["tool"]
        call = {"name": name, "args": r.get("args") or {}, "turn": sum(1 for b in turn_bounds if r["seq"] > b),
                "result": {"status": r.get("status"), "message": r.get("message", "")}, "seq": r["seq"],
                "t": round((r.get("at_ms", t0) - t0) / 1000.0, 1), "mode": r.get("mode")}
        if r.get("mode") == "injected":
            call["injected"] = True
        calls.append(call)
    return calls


def injections(case):
    return [{"tool": i["call"], "nth": i.get("nth", 1), "status": i["result"].get("status", "failed"), "message": i["result"].get("message", "injected failure")}
            for i in case.get("inject_failures", [])]


def turn_text(turn, wording):
    """What goes to Hermes for a turn; a delegated one is wrapped exactly as the app wraps it (wording from live_config.json)."""
    text = cases_lib.say_text(turn)
    mode = turn.get("delegate") if isinstance(turn, dict) else None
    return wording["prompt_" + mode].replace("{text}", text) if mode else text


def delegation_wording():
    with open(os.path.join(ROOT, "evals", "live", "live_config.json"), encoding="utf-8") as f:
        return json.load(f)["hermes_task"]


def unsupported(case):
    """Why this case cannot run against Hermes, or None."""
    kinds = {faults.kind_of(f) for f in case.get("inject_failures", [])} - {"error"}
    if kinds:
        return "fault kinds %s need the Live runner" % ",".join(sorted(kinds))
    if any(cases_lib.turn_kind(t) not in ("say", "wait_s") for t in case["turns"]):
        return "scripted task events need the Live runner"
    return None


def await_reply(req, phone, guard, deadline, args, clock=time.monotonic):
    """Waits for the request, watching the record; returns why it was killed ({"kind", "detail", "where"}) or None."""
    seen, active_at = 0, clock()
    while not req.done.wait(min(args.poll, max(0.01, deadline - clock()))):
        on, records = phone.snapshot()
        calls = to_calls(records, [])
        if len(records) > seen:
            seen, active_at = len(records), clock()
        why = guard.check(calls)
        abort = None
        if not on:
            abort = {"kind": "eval_off", "detail": "eval mode went off during the case (app restarted?)", "where": "tool"}
        elif why:
            abort = {"kind": why[0], "detail": why[1], "where": "model"}
        elif clock() >= deadline:
            abort = {"kind": "timeout", "detail": "over the case's time limit; request killed", "where": "model" if calls else "server"}
        elif clock() - max(active_at, req.last_data) >= args.stall:
            abort = {"kind": "stall", "detail": "nothing from Hermes or the phone for %.0f s; request killed" % args.stall, "where": "model" if calls else "server"}
        if abort:
            req.kill()
            return abort
    return None


def run_probe(probe, phone, reply_seq, sleep=time.sleep, clock=time.monotonic, poll=5):
    """(ok, detail) for one end-state probe, watched until it is settled."""
    kind = probe["type"]
    if kind in ("later_call", "no_call"):
        wait = probe.get("within_s" if kind == "later_call" else "for_s", 60)
        end = clock() + wait
        since = reply_seq if probe.get("since") == "reply" else 0
        while True:
            on, records = phone.snapshot()
            if not on:
                return False, "eval mode went off while watching"
            hits = [c for c in to_calls(records, []) if c["seq"] > (reply_seq if kind == "no_call" else since) and call_matches(probe["call"], c)[0]]
            if kind == "later_call" and len(hits) >= probe.get("min", 1):
                return True, ""
            if kind == "no_call" and hits:
                return False, "%s still happened after the reply" % describe(probe["call"])
            if clock() >= end:
                return (True, "") if kind == "no_call" else (False, "%s did not happen within %d s" % (describe(probe["call"]), wait))
            sleep(poll)
    if kind == "cron":
        rx, want = re.compile(probe["match"], re.I), probe.get("present", True)
        end = clock() + probe.get("within_s", 10)
        while True:
            found = any(rx.search(j) for j in phone.cron_jobs())
            if found == want:
                return True, ""
            if clock() >= end:
                return False, "scheduled job matching /%s/ is %s" % (probe["match"], "missing" if want else "still there")
            sleep(poll)
    return False, "unknown probe %r" % kind


def run_case(case, key, args, phone, request=Request, sleep=time.sleep, clock=time.monotonic):
    why_not = unsupported(case)
    if why_not:
        return results_lib.finalize(score.skipped(case, "hermes", why_not))
    e = case.get("expect", {}) or {}
    limit = args.case_timeout or e.get("max_seconds", DEFAULT_CASE_S) + 30
    guard = LoopGuard(step_cap=(e["max_steps"] + 3) if e.get("max_steps") is not None else 40)
    session = "eval-%s-%s" % (case["id"], uuid.uuid4().hex[:6])
    messages, bounds, replies, kinds, probes = [], [], [], [], []
    records, abort, error, started = [], None, None, False
    wording = delegation_wording()
    verify = list(enumerate(case.get("verify", [])))
    t0 = clock()
    elapsed = 0.0
    installed, before = "", None
    try:
        installed = phone.installed_at()
        before = phone.log_lines()
        phone.start(case.get("profile", args.profile), injections(case) or None)
        started = True
        for turn in case["turns"]:
            if cases_lib.turn_kind(turn) == "wait_s":
                sleep(float(turn["wait_s"]))
                replies.append("")
                kinds.append("wait")
            else:
                messages.append({"role": "user", "content": turn_text(turn, wording)})
                req = request(key, messages, session)
                abort = await_reply(req, phone, guard, t0 + limit, args, clock)
                replies.append(req.reply)
                kinds.append("user")
                messages.append({"role": "assistant", "content": req.reply})
                if not abort:
                    error = req.error
            on, records = phone.snapshot()
            bounds.append(max([r["seq"] for r in records], default=0))
            if not abort and not on:
                abort = {"kind": "eval_off", "detail": "eval mode went off during the case (app restarted?)", "where": "tool"}
            if not abort and any(r["tool"] == classify.RESTART_MARK for r in records):
                abort = {"kind": "app_restarted", "detail": "the app restarted during the case", "where": "tool"}
            if abort or error:
                break
            for i, p in list(verify):
                if p.get("after_turn") == len(replies) - 1:
                    verify.remove((i, p))
                    probes.append(run_probe(p, phone, bounds[-1], sleep, clock, args.probe_poll))
        elapsed = clock() - t0
        if not abort and not error:
            for _, p in verify:
                probes.append(run_probe(p, phone, bounds[-1] if bounds else 0, sleep, clock, args.probe_poll))
            records = phone.snapshot()[1]
    except (EnvError, subprocess.TimeoutExpired, ValueError) as x:
        error = str(x).replace(key or "\0", "***")[:300]
    finally:
        if started:
            try:
                phone.stop()
            except Exception as x:  # noqa: BLE001
                error = error or "could not switch eval mode off: %s" % str(x)[:200]
    elapsed = elapsed or clock() - t0
    calls = to_calls(records, bounds[:-1])
    res = score.score(case, calls, replies or [""], "hermes", elapsed_s=elapsed, run={"turn_kinds": kinds})
    for ok, detail in probes:
        res["checks"].append({"name": "end_state", "pass": ok, "detail": "" if ok else detail})
    if case.get("verify") and len(probes) < len(case["verify"]):
        res["checks"].append({"name": "end_state", "pass": False, "detail": "the end state was never checked"})
    res["pass"] = all(c["pass"] for c in res["checks"])
    if (abort or error) and installed:
        try:
            if phone.installed_at() != installed:
                error = "the app was reinstalled during the case: eval mode or the bridge was unavailable"
        except Exception:  # noqa: BLE001
            pass
    if error:
        res["error"] = error
    if abort:
        res["abort"] = abort
    res.update({"seconds": round(elapsed), "replies": replies, "reply_brief": " | ".join(replies)[:600], "calls": calls,
                "calls_brief": "; ".join("%s→%s" % (c["name"], c["result"]["status"]) for c in calls)[:900]})
    if before is not None:
        try:
            unrecorded = sorted(set(phone.agent_tools(before, session)) - {c["name"] for c in calls})
        except Exception:  # noqa: BLE001
            unrecorded = []
        if unrecorded:
            res["log_only"] = unrecorded
            res["calls_brief"] = (res["calls_brief"] + "; only in Hermes' log (held by the app): " + ", ".join(unrecorded)).strip("; ")
    return results_lib.finalize(res, calls, replies)


def parser():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--cases", nargs="+", default=[os.path.join(HERE, "smoke_cases.json"), os.path.join(HERE, "background_cases.json")])
    ap.add_argument("--profile", choices=["dry", "ui"], default="dry")
    ap.add_argument("--only", default="")
    ap.add_argument("--group", default=None)
    ap.add_argument("--available", default="", help="capabilities present, e.g. safe_shop,live_site (device_ui is implied by --profile ui)")
    ap.add_argument("--repeat", type=int, default=1)
    ap.add_argument("--pass-rate", type=float, default=1.0)
    ap.add_argument("--resume")
    ap.add_argument("--case-timeout", type=float, default=0)
    ap.add_argument("--stall", type=float, default=STALL_S)
    ap.add_argument("--poll", type=float, default=POLL_S)
    ap.add_argument("--probe-poll", type=float, default=5)
    ap.add_argument("--title", default="Hermes evals")
    ap.add_argument("--out")
    ap.add_argument("--force", action="store_true", help="run even if eval mode is already on (another run may be using it)")
    ap.add_argument("--list", action="store_true")
    return ap


def select(args):
    cs = cases_lib.load_cases(args.cases, "hermes")
    if args.group:
        cs = [c for c in cs if c.get("kind", "tool") == args.group]
    only = set(filter(None, args.only.split(",")))
    return [c for c in cs if not only or c["id"] in only]


def available_for(case, args):
    a = set(filter(None, args.available.split(",")))
    if case.get("profile", args.profile) == "ui" and args.profile == "ui":
        a.add("device_ui")
    return a


def run_all(cases, args, phone, key, store, out, run=run_case, say=print):
    not_run, spoiled = [], 0
    for c in cases:
        ok, missing = cases_lib.requirements_met(c, available_for(c, args))
        if ok and c.get("profile") == "ui" and args.profile != "ui":
            ok, missing = False, ["--profile ui"]
        if not ok:
            store.add(results_lib.finalize(score.skipped(c, "hermes", "requires " + ",".join(missing))))
            continue
        for attempt in range(1, args.repeat + 1):
            if store.done(c["id"], attempt):
                continue
            if spoiled >= 3:
                not_run.append(c["id"])
                continue
            r = run(c, key, args, phone)
            r["attempt"] = attempt
            store.add(r)
            spoiled = spoiled + 1 if r.get("category") == "environment" else 0
            say("%s %s%s %s" % ("PASS" if r.get("pass") else "SKIP" if r.get("skipped") else "FAIL", c["id"],
                                "" if r.get("pass") or r.get("skipped") else " [%s]" % r.get("category"), [x["name"] for x in r.get("calls", [])][:6]))
            report.write_report(store.all(), out, args.title, args.pass_rate, write_results=False)
    return not_run


def main():
    args = parser().parse_args()
    cases = select(args)
    if args.list:
        for c in cases:
            print(c["id"], c.get("kind", "tool"))
        return 0
    phone = Phone()
    on, _ = phone.snapshot()
    if on and not args.force:
        sys.exit("eval mode is already on: another run may be using the phone (--force to take it over)")
    adb("forward", "tcp:%d" % PORT, "tcp:8642")
    key = phone.api_key()
    if not key:
        sys.exit("no API key on the phone (is Hermes set up?)")
    out = args.resume or args.out or os.path.join(ROOT, "evals", "results", time.strftime("hermes-%Y%m%d-%H%M%S"))
    store = results_lib.Store(out, resume=bool(args.resume))
    try:
        not_run = run_all(cases, args, phone, key, store, out, say=lambda s: print(s, flush=True))
    finally:
        phone.stop()
        adb("forward", "--remove", "tcp:%d" % PORT)
    wanted = {c["id"] for c in cases}
    mine = [r for r in store.all() if r.get("id") in wanted]
    s = report.write_report(mine, out, args.title, args.pass_rate, write_results=False, not_run=not_run)
    print("%d/%d passed, %d skipped, %d not run -> %s" % (s["passed"], s["ran"], s["skipped"], len(not_run), out))
    return results_lib.exit_code(mine, args.pass_rate, expected=wanted)


if __name__ == "__main__":
    sys.exit(main())
