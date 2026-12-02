#!/usr/bin/env python3
"""Hermes eval runner. Drives the real Hermes agent on the phone through its API and scores the tool calls the app saw.

  python3 evals/hermes/run.py [--cases FILE_OR_DIR ...] [--profile dry|ui] [--only id,id] [--group kind] [--no-dump] [--title T]

Needs the phone on adb with a DEBUG build (eval mode, see app/src/debug). Per case: EVAL_START (clears the record), one API request per turn in a
fresh Hermes session, EVAL_DUMP and read files/eval/calls.jsonl. The API key is read on the phone at run time and never printed or stored.
Cross-check: Hermes's own agent.log lists the deskbot_* tools it called; a mismatch is reported as a warning.
"""
import argparse, datetime, json, os, subprocess, sys, time, urllib.request, uuid

HERE = os.path.dirname(os.path.abspath(__file__)); ROOT = os.path.dirname(os.path.dirname(HERE))
sys.path.insert(0, HERE)
import scoring  # noqa: E402

PKG = "com.rishitgoklani.hermes_front_mobile"
TERMUX = "/data/data/com.termux/files/home/.hermes"
PORT = 18642


def adb(*args, timeout=60):
    return subprocess.run(["adb", *args], capture_output=True, text=True, timeout=timeout).stdout


def su(cmd, timeout=60):
    return adb("shell", "su", "-c", f"'{cmd}'", timeout=timeout)


def api_key():
    line = su(f"grep -E \"^API_SERVER_KEY=\" {TERMUX}/.env").strip()
    return line.split("=", 1)[1].strip().strip('"') if "=" in line else ""


def broadcast(action, *extra):
    return adb("shell", "am", "broadcast", "-n", f"{PKG}/.EvalReceiver", "-a", f"{PKG}.{action}", *extra).strip()


def load_cases(paths, group=None, only=None):
    files = []
    for p in paths:
        if os.path.isdir(p):
            for r, _, fs in os.walk(p):
                files += [os.path.join(r, f) for f in sorted(fs) if f.endswith(".json")]
        else:
            files.append(p)
    cases = []
    for f in files:
        data = json.load(open(f))
        for c in (data["cases"] if isinstance(data, dict) else data):
            backends = c.get("backends", ["live", "hermes"])
            if "hermes" not in backends or (group and c.get("kind", "tool") != group) or (only and c["id"] not in only):
                continue
            cases.append(c)
    return cases


def ask(key, messages, session):
    body = json.dumps({"model": "hermes-agent", "messages": messages, "user": session}).encode()
    req = urllib.request.Request(f"http://127.0.0.1:{PORT}/v1/chat/completions", body,
                                 {"Authorization": f"Bearer {key}", "Content-Type": "application/json", "X-Hermes-Session-Id": session})
    with urllib.request.urlopen(req, timeout=300) as r:
        return json.load(r)["choices"][0]["message"]["content"] or ""


def read_calls():
    broadcast("EVAL_DUMP")
    out = su(f"cat /data/data/{PKG}/files/eval/calls.jsonl", timeout=30)
    return [json.loads(l) for l in out.splitlines() if l.strip().startswith("{")]


def to_calls(records, turn_bounds):
    calls = []
    for r in records:
        if r.get("source") != "bridge":
            continue
        name = r["tool"][len("deskbot_"):] if r["tool"].startswith("deskbot_") else r["tool"]
        turn = sum(1 for b in turn_bounds if r["seq"] > b)
        calls.append({"name": name, "args": r.get("args") or {}, "turn": turn, "mode": r.get("mode"), "status": r.get("status"), "message": r.get("message", ""), "t": r.get("at_ms")})
    return calls


def agent_tools(since_lines):
    out = su(f"tail -n +{since_lines + 1} {TERMUX}/logs/agent.log", timeout=30)
    return sorted({l.split("tool ")[1].split(" ")[0][len("deskbot_"):] for l in out.splitlines() if "agent.tool_executor: tool deskbot_" in l})


def log_lines():
    try: return int(su(f"wc -l < {TERMUX}/logs/agent.log").strip() or 0)
    except ValueError: return 0


def run_case(case, key, profile):
    session = f"eval-{case['id']}-{uuid.uuid4().hex[:6]}"
    inject = [{"tool": i["call"], "nth": i.get("nth", 1), "status": "failed", "message": i["result"] if isinstance(i["result"], str) else json.dumps(i["result"])} for i in case.get("inject_failures", [])]
    broadcast("EVAL_START", "--es", "profile", case.get("profile", profile), *(["--es", "inject", json.dumps(inject)] if inject else []))
    before = log_lines(); messages = []; bounds = []; replies = []; t0 = time.time()
    for turn in case["turns"]:
        messages.append({"role": "user", "content": turn if isinstance(turn, str) else turn["say"]})
        try: reply = ask(key, messages, session)
        except Exception as e: reply = f"[request failed: {e}]"
        messages.append({"role": "assistant", "content": reply}); replies.append(reply)
        recs = read_calls(); bounds.append(max([r["seq"] for r in recs], default=0))
    elapsed = time.time() - t0
    records = read_calls(); broadcast("EVAL_STOP")
    calls = to_calls(records, bounds[:-1])
    res = scoring.score(case, calls, replies[-1], "hermes", elapsed)
    res.update({"reply": replies[-1][:400], "seconds": round(elapsed), "called": [c["name"] for c in calls], "hermes_log": agent_tools(before)})
    seen = {c["name"] for c in calls}
    res["log_mismatch"] = sorted(set(res["hermes_log"]) ^ seen) if res["hermes_log"] else []
    return res


def write_report(results, out_dir, title):
    os.makedirs(out_dir, exist_ok=True)
    json.dump(results, open(os.path.join(out_dir, "results.json"), "w"), indent=1)
    by = {}
    for r in results: by.setdefault(r.get("kind", "tool"), []).append(r)
    lines = [f"# {title}", f"{sum(r['pass'] for r in results)}/{len(results)} passed", ""]
    for kind, rs in sorted(by.items()):
        lines.append(f"## {kind}: {sum(r['pass'] for r in rs)}/{len(rs)}")
        for r in rs:
            bad = "; ".join(f"{c['check']} ({c['detail']})" if c["detail"] else c["check"] for c in r["checks"] if not c["pass"])
            prog = f" progress {r['progress']:.0%}" if r.get("progress") is not None else ""
            lines.append(f"- {'PASS' if r['pass'] else 'FAIL'} {r['id']}{prog} [{r['calls']} calls, {r['seconds']}s]" + (f": {bad}" if bad else ""))
        lines.append("")
    open(os.path.join(out_dir, "summary.md"), "w").write("\n".join(lines))
    return "\n".join(lines)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--cases", nargs="+", default=[os.path.join(HERE, "smoke_cases.json"), os.path.join(HERE, "long_tasks.json")])
    ap.add_argument("--profile", default="dry"); ap.add_argument("--only", default=""); ap.add_argument("--group", default=None)
    ap.add_argument("--title", default="Hermes evals"); ap.add_argument("--out", default=None)
    a = ap.parse_args()
    cases = load_cases(a.cases, a.group, set(filter(None, a.only.split(","))))
    adb("forward", f"tcp:{PORT}", "tcp:8642")
    key = api_key()
    if not key: sys.exit("no API key on the phone (is Hermes set up?)")
    out = a.out or os.path.join(ROOT, "evals", "results", "hermes-" + datetime.date.today().isoformat())
    results = []
    try:
        for c in cases:
            r = run_case(c, key, a.profile); results.append(r)
            print(("PASS" if r["pass"] else "FAIL"), c["id"], r["called"][:6], flush=True)
    finally:
        broadcast("EVAL_STOP"); adb("forward", "--remove", f"tcp:{PORT}")
    print(write_report(results, out, a.title))


if __name__ == "__main__":
    main()
