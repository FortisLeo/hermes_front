#!/usr/bin/env python3
"""Runs eval cases and scenarios against Gemini Live: one fresh session per case, the exact setup the app sends.

  uv run --with websockets evals/live/run.py [--cases evals/cases ...] [--only tool,tool] [--group name] [--ids id,id]
        [--repeat N] [--pass-rate 1.0] [--retries 3] [--resume DIR] [--model M] [--executor fixture|bridge]
        [--available device_ui,live_site] [--concurrency 3] [--case-timeout S] [--stall S] [--out evals/results/<stamp>] [--list]

Key: GEMINI_API_KEY, else read from the phone's app settings (never printed). --executor bridge sends tool calls to the real
phone through the tool bridge (adb forward + token read at runtime), one case at a time and only inside the app's eval mode
(debug build): profile ui for cases that need the screen, dry otherwise, so payments are always refused by the phone and nothing
else changes it. fixture mode answers from evals/fixtures. hermes_task is
the app's own tool and is always played by the simulator (evals/lib/hermes_sim.py).

Every case has a hard wall-clock limit and a stall limit, results are written as cases end, and --resume DIR continues a run.
Exit code: 0 all cases meet the pass rate, 1 some do not (or were not run), 2 nothing could be judged.
"""
import argparse
import asyncio
import json
import os
import random
import sys
import time

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
sys.path.insert(0, ROOT)
from evals.lib import bridge as bridge_lib, cases as cases_lib, classify, executors, faults, hermes_sim, report, results as results_lib, score  # noqa: E402
from evals.hermes import run as hermes_run  # noqa: E402
from evals.live import keys, session  # noqa: E402

ENDPOINT = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
SETUP_TIMEOUT = 20
STALL_S = 45          # no speech, tool call or end of turn for this long: the turn is hung
SOFT_S = 8            # after a tool call that ended the generation, silence this long ends the turn
SETTLE_S = 8          # after a report that arrived mid-turn, wait this long for the model to add something
BREAKER = 5           # this many runs in a row spoiled by the environment stop the whole run


def load_json(p):
    with open(p, encoding="utf-8") as f:
        return json.load(f)


class Env:
    """What every case run needs."""

    def __init__(self, args, config, defaults, skills, key="", client=None, connect=None, phone=None):
        self.args, self.config, self.defaults, self.skills = args, config, defaults, skills
        self.key, self.client, self.connect, self.phone = key, client, connect, phone


class EvalOnly:
    """Lets a call reach the real phone only while its eval mode is on, so the payment stop and the dry fakes are in force."""

    def __init__(self, phone, inner):
        self.phone, self.inner, self.lost = phone, inner, False

    def __call__(self, name, args):
        if name not in ("read_skill", "end_conversation"):
            try:
                self.lost = self.lost or not self.phone.snapshot()[0]
            except Exception:  # noqa: BLE001
                self.lost = True
        if self.lost:
            return {"status": "failed", "message": "bridge unreachable: eval mode is off, nothing is sent to the phone"}, False
        return self.inner(name, args)


def make_driver(env, case):
    json_params = {k: set(v) for k, v in env.config.get("json_params", {}).items()}
    if env.client is not None:
        if env.phone is None:
            raise RuntimeError("refusing to run against the phone without eval mode")
        inner = EvalOnly(env.phone, bridge_lib.BridgeExecutor(env.client, json_params, env.skills))
    else:
        inner = executors.FixtureExecutor(case, env.defaults, env.skills, json_params)
    sim = hermes_sim.HermesSim(case.get("hermes"), env.config["hermes_task"])
    injector = faults.FailureInjector(hermes_sim.SimExecutor(sim, inner), case.get("inject_failures"))
    return session.CaseDriver(case, injector, sim=sim, injector=injector)


class Link:
    """The socket of one case, reopened the way the app reopens it."""

    def __init__(self, env, drv):
        self.env, self.drv, self.ws = env, drv, None

    async def open(self, handle=None):
        self.ws = await self.env.connect("%s?key=%s" % (ENDPOINT, self.env.key), max_size=None, ping_interval=20)
        await self.send(session.setup_message(self.env.config, self.env.args.model, handle))
        while True:
            msg = await self.recv(SETUP_TIMEOUT)
            if msg is None:
                raise RuntimeError("Gemini Live did not answer in time")
            self.drv.on_server({k: v for k, v in msg.items() if k == "sessionResumptionUpdate"})
            if "setupComplete" in msg:
                return

    async def send(self, obj):
        await self.ws.send(json.dumps(obj))

    async def recv(self, timeout):
        try:
            raw = await asyncio.wait_for(self.ws.recv(), max(0.05, timeout))
        except asyncio.TimeoutError:
            return None
        return json.loads(raw if isinstance(raw, str) else raw.decode("utf-8"))

    async def close(self):
        if self.ws is not None:
            ws, self.ws = self.ws, None
            try:
                await asyncio.wait_for(ws.close(), 3)
            except Exception:  # noqa: BLE001
                pass


async def answer(link, drv, out):
    """Sends tool responses, carrying out whatever faults the call asked for first."""
    effects, drv.effects = drv.effects, []
    kinds = {e["kind"] for e in effects}
    for e in effects:
        if e["kind"] == "slow":
            drv.notes.append("tool answer held %.0f s" % e["delay_s"])
            await asyncio.sleep(e["delay_s"])
            drv.progress_at = drv.clock()
    if "app_kill" in kinds:
        drv.notes.append("app killed during a call")
        await link.close()
        if drv.sim:
            drv.sim.app_restart()
        drv.handle = None
        await link.open()
        drv.turn_done = True      # the old conversation, and the turn in it, are gone
        return
    if "drop" in kinds:
        drv.notes.append("connection dropped, resumed %s a handle" % ("with" if drv.handle else "without"))
        await link.close()
        resumed = drv.handle
        await link.open(resumed)
        if not resumed:
            drv.turn_done = True  # a fresh session knows nothing of the pending call
            return
        drv.progress_at = drv.clock()
    for o in out:
        await link.send(o)


async def finish_turn(env, link, drv, deadline, during=None):
    """Reads until the turn is over, the case is cut off or the model stalls. [during]: (seconds, task) for a report that arrives
    during the turn; like the app, it is passed on at once when the bot is idle and otherwise when its answer ends."""
    stall = env.args.stall
    due = drv.clock() + during[0] if during else None
    settling = False
    while not drv.abort:
        if drv.turn_done and due is None:
            if not settling:
                return
        now = drv.clock()
        if due is not None and now >= due and not drv.answering():
            notes, speak = drv.deliver(during[1], new_turn=False)
            for n in notes:
                await link.send(n)
            due, settling = None, speak
            drv.progress_at = drv.clock()
            if speak:
                drv.turn_done = False
        if drv.elapsed() >= deadline:
            drv.stop("timeout", "over the case's time limit of %.0f s" % deadline, "tool" if drv.in_tool else "server" if drv.idle_s() > stall / 2 else "model")
            return
        quiet = SOFT_S if drv.soft_done else SETTLE_S if (settling and drv.turn_done) else stall
        left = min(quiet - drv.idle_s(), deadline - drv.elapsed())
        if due is not None and drv.clock() < due:
            left = min(left, due - drv.clock())
        msg = await link.recv(left)
        if msg is None:
            if due is not None and drv.clock() >= due and not drv.answering():
                continue
            if drv.idle_s() < quiet - 0.05:
                continue
            if drv.soft_done:                      # the tool call ended the generation and the model stayed silent
                drv.turn_done, drv.soft_done = True, False
                settling = False
            elif settling and drv.turn_done:
                return
            else:
                drv.stop("stall", "nothing from the model for %.0f s" % stall, "server" if not drv.replies[drv.turn] and not drv.turn_calls else "model")
            continue
        out = await asyncio.to_thread(drv.on_server, msg)
        if out or drv.effects:
            await answer(link, drv, out)


async def converse(env, case, drv, deadline):
    link = Link(env, drv)
    try:
        await link.open()
        turns = case["turns"]
        for i, turn in enumerate(turns):
            kind = cases_lib.turn_kind(turn)
            during = None
            if kind == "say":
                await link.send(drv.start_turn(cases_lib.say_text(turn)))
                if isinstance(turn, dict) and "deliver_during" in turn:
                    during = (float(turn.get("after_s", 1.5)), turn["deliver_during"])
            elif kind == "deliver":
                notes, _ = drv.deliver(turn["deliver"], progress_only=turn.get("progress_only", False))
                for n in notes:
                    await link.send(n)
            elif kind == "app_restart":
                await link.close()
                drv.app_restart()
                await link.open()
            else:
                drv.pause()
                await asyncio.sleep(float(turn["wait_s"]))
            await finish_turn(env, link, drv, deadline, during)
            if drv.abort:
                return
            if drv.ended:
                if any(cases_lib.turn_kind(t) == "say" for t in turns[i + 1:]):
                    drv.stop("ended_early", "the bot ended the conversation with the user still talking", "model")
                return
    finally:
        await link.close()


def limits_for(env, case):
    e = case.get("expect", {}) or {}
    deadline = env.args.case_timeout or e.get("max_seconds", 180) + 30
    waits = sum(float(t.get("wait_s", 0)) for t in case["turns"] if isinstance(t, dict))
    waits += sum(float(f.get("delay_s", 0)) for f in case.get("inject_failures", []))
    return deadline + waits


async def run_once(env, case):
    """One attempt, always ending in a final result: a hang is cut off by the clock, an exception becomes an error."""
    drv = make_driver(env, case)
    deadline = limits_for(env, case)
    error = None
    switched = False
    try:
        if env.client is not None:
            profile = env.args.profile or ("ui" if "device_ui" in case.get("requires", []) else "dry")
            await asyncio.to_thread(env.phone.start, profile)
            switched = True
        await asyncio.wait_for(converse(env, case, drv, deadline), deadline + SETUP_TIMEOUT)
    except asyncio.TimeoutError:
        drv.stop("timeout", "hung: killed after %.0f s" % (deadline + SETUP_TIMEOUT), "tool" if drv.in_tool else "server" if not drv.calls else "model")
    except Exception as e:  # noqa: BLE001
        error = keys.redact("%s: %s" % (type(e).__name__, e), env.key)[:300]
    finally:
        if switched:
            try:
                on, records = await asyncio.to_thread(env.phone.snapshot)
                if not on or any(r.get("tool") == classify.RESTART_MARK for r in records):
                    drv.stop("eval_off" if not on else "app_restarted", "eval mode was lost during the case (app restarted?)", "tool")
                await asyncio.to_thread(env.phone.stop)
            except Exception as e:  # noqa: BLE001
                error = error or "adb: could not switch eval mode off: %s" % str(e)[:200]
    try:
        res = score.score(case, drv.calls, drv.replies or [""], "live", known_tools=set(env.config["tool_names"]), elapsed_s=drv.elapsed(), run=drv.run_info())
    except Exception as e:  # noqa: BLE001
        res = score.skipped(case, "live", "")
        res.update({"skipped": False, "pass": False})
        error = error or "scorer failed: %s: %s" % (type(e).__name__, e)
    if error:
        res["error"] = error
    if drv.abort:
        res["abort"] = drv.abort
    res.update({"latency": drv.latency, "usage": drv.usage, "calls_brief": drv.calls_brief(), "reply_brief": " | ".join(drv.replies)[:600],
                "replies": drv.replies, "calls": drv.calls, "notes": drv.notes, "seconds": round(drv.elapsed(), 1)})
    return results_lib.finalize(res, drv.calls, drv.replies)


def should_retry(res):
    """Retry only what the environment spoiled in a way that passes: quota, 429/5xx, a dropped or silent connection."""
    if res.get("category") != "environment":
        return False
    return classify.retryable(res.get("error") or (res.get("abort") or {}).get("detail") or "")


async def run_case(env, case, attempt=1, sleep=asyncio.sleep):
    tries = 0
    while True:
        tries += 1
        res = await run_once(env, case)
        if tries > env.args.retries or not should_retry(res):
            res.update({"attempt": attempt, "tries": tries})
            return res
        await sleep(min(90, 5 * 2 ** tries) + random.random() * 3)


async def run_all(env, todo, store, out_dir, title, run=run_case, say=print):
    """Runs (case, attempt) pairs, writing each result as it lands; stops early when the environment keeps failing."""
    sem = asyncio.Semaphore(env.args.concurrency)
    state = {"done": 0, "spoiled": 0, "stopped": False}
    not_run = []

    async def one(case, attempt):
        async with sem:
            if state["stopped"]:
                not_run.append(case["id"])
                return
            r = await run(env, case, attempt)
            store.add(r)
            state["done"] += 1
            state["spoiled"] = state["spoiled"] + 1 if r.get("category") == "environment" else 0
            if state["spoiled"] >= BREAKER and not state["stopped"]:
                state["stopped"] = True
                say("stopping: %d runs in a row failed because of the environment; resume with --resume %s" % (BREAKER, out_dir))
            say("%s %s%s (%d/%d)" % ("PASS" if r.get("pass") else "FAIL", r["id"], "" if r.get("pass") else " [%s]" % r.get("category"), state["done"], len(todo)))
            report.write_report(store.all(), out_dir, title, env.args.pass_rate, write_results=False)

    await asyncio.gather(*[one(c, a) for c, a in todo])
    return not_run


def select(args):
    paths = args.cases or [os.path.join(ROOT, "evals", "cases")]
    only = [t for t in (args.only or "").split(",") if t]
    cs = cases_lib.load_cases(paths, "live", only_tools=only or None)
    if args.group:
        wanted = args.group.split(",")
        cs = [c for c in cs if any(g in c["_group"] for g in wanted)]
    if args.id:
        cs = [c for c in cs if args.id in c["id"]]
    if args.ids:
        ids = set(open(args.ids[1:]).read().split() if args.ids.startswith("@") else args.ids.split(","))
        cs = [c for c in cs if c["id"] in ids]
    return cs


def plan(cases, available, repeat, store):
    """(to run as (case, attempt), skipped results)."""
    todo, skipped = [], []
    for c in cases:
        ok, missing = cases_lib.requirements_met(c, available)
        if not ok:
            r = results_lib.finalize(score.skipped(c, "live", "requires " + ",".join(missing)))
            skipped.append(r)
        elif c.get("verify"):
            skipped.append(results_lib.finalize(score.skipped(c, "live", "end-state probes need the Hermes runner")))
        else:
            todo += [(c, a) for a in range(1, repeat + 1) if not store.done(c["id"], a)]
    return todo, skipped


async def main_async(args):
    from websockets.asyncio.client import connect  # imported late so --list works without the package
    config = load_json(os.path.join(ROOT, "evals", "live", "live_config.json"))
    defaults = load_json(os.path.join(ROOT, "evals", "fixtures", "default_results.json"))
    skills = executors.SkillReader(os.path.join(ROOT, "hermes-skills", "deskbot"))
    key = keys.gemini_key()
    client = phone = None
    available = set(a for a in (args.available or "").split(",") if a) | {"hermes_task"}
    if args.executor == "bridge":
        port = 18643
        bridge_lib.forward(port)
        client = bridge_lib.BridgeClient(bridge_lib.read_token(), port=port)
        phone = hermes_run.Phone()
        if phone.snapshot()[0]:
            raise SystemExit("eval mode is already on: another run may be using the phone")
        available |= {"device_ui"}
        args.concurrency = 1
    out = args.resume or args.out or os.path.join(ROOT, "evals", "results", time.strftime("live-%Y%m%d-%H%M%S"))
    store = results_lib.Store(out, resume=bool(args.resume))
    cases = select(args)
    todo, skipped = plan(cases, available, args.repeat, store)
    for r in skipped:
        store.add(r)
    env = Env(args, config, defaults, skills, key, client, connect, phone)
    title = "Gemini Live evals (%s)" % (args.model or config["model"])
    not_run = await run_all(env, todo, store, out, title, say=lambda s: print(s, flush=True))
    wanted = {c["id"] for c in cases}
    mine = [r for r in store.all() if r.get("id") in wanted]
    s = report.write_report(mine, out, title, args.pass_rate, write_results=False, not_run=not_run)
    print("%d/%d passed (%.1f%%; %.1f%% of the %d runs the environment did not spoil), %d skipped, %d not run -> %s"
          % (s["passed"], s["ran"], s["pass_rate"], s["judged_rate"], s["judged"], s["skipped"], len(not_run), out))
    code = results_lib.exit_code(mine, args.pass_rate, expected=wanted)
    return code


def parser():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--cases", nargs="*", help="case/scenario files or directories (default evals/cases)")
    ap.add_argument("--only", help="comma-separated tools")
    ap.add_argument("--group", help="substrings of the case file name, comma-separated")
    ap.add_argument("--id", help="substring of the case id")
    ap.add_argument("--ids", help="comma-separated case ids, or @file with one per line")
    ap.add_argument("--repeat", type=int, default=1)
    ap.add_argument("--pass-rate", type=float, default=1.0, help="share of scored repeats a case must pass")
    ap.add_argument("--retries", type=int, default=3, help="extra tries for quota/429/network trouble")
    ap.add_argument("--resume", help="a results directory to continue: finished cases are not run again")
    ap.add_argument("--case-timeout", type=float, default=0, help="hard wall-clock limit per case in seconds (default: max_seconds + 30)")
    ap.add_argument("--stall", type=float, default=STALL_S, help="seconds without progress that end a case")
    ap.add_argument("--model")
    ap.add_argument("--executor", choices=["fixture", "bridge"], default="fixture")
    ap.add_argument("--profile", choices=["dry", "ui"], help="eval profile for --executor bridge (default: ui for device_ui cases, else dry)")
    ap.add_argument("--available", default="", help="capabilities present, e.g. live_site (hermes_task is simulated; device_ui is implied by --executor bridge)")
    ap.add_argument("--concurrency", type=int, default=3)
    ap.add_argument("--out")
    ap.add_argument("--list", action="store_true", help="list the selected cases and exit")
    return ap


def main():
    args = parser().parse_args()
    if args.list:
        for c in select(args):
            print(c["id"], "|", c["_group"], "|", c.get("kind", "tool"))
        return 0
    return asyncio.run(main_async(args))


if __name__ == "__main__":
    sys.exit(main())
