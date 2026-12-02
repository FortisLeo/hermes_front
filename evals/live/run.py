#!/usr/bin/env python3
"""Runs eval cases and scenarios against Gemini Live: one fresh session per case, the exact setup the app sends.

  uv run --with websockets evals/live/run.py [--cases evals/cases ...] [--only tool,tool] [--group name] [--repeat N]
                                             [--model M] [--executor fixture|bridge] [--available device_ui,hermes_task]
                                             [--concurrency 3] [--out evals/results/<stamp>] [--list]

Key: GEMINI_API_KEY, else read from the phone's app settings (never printed). --executor bridge sends tool calls to the real
phone through the tool bridge (adb forward + token read at runtime); fixture mode answers from evals/fixtures.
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
from evals.lib import bridge as bridge_lib, cases as cases_lib, executors, report, score  # noqa: E402
from evals.live import keys, session  # noqa: E402

ENDPOINT = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
TURN_TIMEOUT = 75


def load_json(p):
    with open(p, encoding="utf-8") as f:
        return json.load(f)


def make_executor(args, case, defaults, config, skills, client):
    json_params = {k: set(v) for k, v in config.get("json_params", {}).items()}
    if client is not None:
        inner = bridge_lib.BridgeExecutor(client, json_params, skills)
    else:
        inner = executors.FixtureExecutor(case, defaults, skills, json_params)
    return executors.FailureInjector(inner, case.get("inject_failures"))


async def run_case(args, case, config, defaults, skills, key, client, ws_connect, sem):
    async with sem:
        attempts = 0
        while True:
            attempts += 1
            try:
                return await _run_case(args, case, config, defaults, skills, key, client, ws_connect)
            except Exception as e:  # noqa: BLE001
                msg = keys.redact(str(e), key)
                if attempts < 4 and ("429" in msg or "503" in msg or "1011" in msg or "1008" in msg or "quota" in msg.lower()):
                    await asyncio.sleep(min(60, 4 * 2 ** attempts) + random.random() * 3)
                    continue
                r = score.skipped(case, "live", "error")
                r.update({"skipped": False, "pass": False, "error": msg[:300], "checks": [{"name": "run", "pass": False, "detail": msg[:300]}]})
                return r


async def _run_case(args, case, config, defaults, skills, key, client, ws_connect):
    ex = make_executor(args, case, defaults, config, skills, client)
    drv = session.CaseDriver(case, ex)
    e = case.get("expect", {}) or {}
    deadline = e.get("max_seconds", 180) + 30
    t_start = time.monotonic()
    async with ws_connect("%s?key=%s" % (ENDPOINT, key), max_size=None, ping_interval=20) as ws:
        await ws.send(json.dumps(session.setup_message(config, args.model)))
        while True:
            raw = await asyncio.wait_for(ws.recv(), 20)
            msg = json.loads(raw if isinstance(raw, str) else raw.decode("utf-8"))
            if "setupComplete" in msg:
                break
        for text in case["turns"]:
            await ws.send(json.dumps(drv.start_turn(text)))
            while not drv.turn_done and not drv.aborted:
                left = min(8 if drv.soft_done else TURN_TIMEOUT, deadline - (time.monotonic() - t_start))
                if left <= 0:
                    drv.aborted = "timeout"
                    break
                try:
                    raw = await asyncio.wait_for(ws.recv(), left)
                except asyncio.TimeoutError:
                    if drv.soft_done:       # the tool call ended the generation and the model stayed silent
                        drv.turn_done = True
                    else:
                        drv.aborted = "timeout"
                    break
                msg = json.loads(raw if isinstance(raw, str) else raw.decode("utf-8"))
                for out in await asyncio.to_thread(drv.on_server, msg):
                    await ws.send(json.dumps(out))
            if drv.aborted or drv.ended:
                break
    res = score.score(case, drv.calls, drv.replies, "live", known_tools=set(config["tool_names"]), elapsed_s=drv.elapsed())
    if drv.aborted:
        res["checks"].append({"name": "run", "pass": False, "detail": drv.aborted})
        res["pass"] = False
    res.update({"latency": drv.latency, "usage": drv.usage, "calls_brief": drv.calls_brief(), "reply_brief": " | ".join(drv.replies)[:400], "notes": drv.notes})
    return res


def select(args):
    paths = args.cases or [os.path.join(ROOT, "evals", "cases")]
    only = [t for t in (args.only or "").split(",") if t]
    cs = cases_lib.load_cases(paths, "live", only_tools=only or None)
    if args.group:
        cs = [c for c in cs if args.group in c["_group"]]
    if args.id:
        cs = [c for c in cs if args.id in c["id"]]
    return cs


async def main_async(args):
    from websockets.asyncio.client import connect  # imported late so --list works without the package
    config = load_json(os.path.join(ROOT, "evals", "live", "live_config.json"))
    defaults = load_json(os.path.join(ROOT, "evals", "fixtures", "default_results.json"))
    skills = executors.SkillReader(os.path.join(ROOT, "hermes-skills", "deskbot"))
    key = keys.gemini_key()
    client = None
    available = set(a for a in (args.available or "").split(",") if a)
    if args.executor == "bridge":
        port = 18643
        bridge_lib.forward(port)
        client = bridge_lib.BridgeClient(bridge_lib.read_token(), port=port)
        available |= {"device_ui"}
    todo, results = [], []
    for c in select(args):
        ok, missing = cases_lib.requirements_met(c, available)
        if not ok:
            results.append(score.skipped(c, "live", "requires " + ",".join(missing)))
        else:
            todo += [c] * args.repeat
    sem = asyncio.Semaphore(args.concurrency)
    done = 0

    async def one(c):
        nonlocal done
        r = await run_case(args, c, config, defaults, skills, key, client, connect, sem)
        done += 1
        print("%s %s (%d/%d)" % ("PASS" if r.get("pass") else "FAIL", r["id"], done, len(todo)), flush=True)
        return r

    results += await asyncio.gather(*[one(c) for c in todo])
    out = args.out or os.path.join(ROOT, "evals", "results", time.strftime("live-%Y%m%d-%H%M%S"))
    s = report.write_report(results, out, "Gemini Live evals (%s)" % (args.model or config["model"]))
    print("%d/%d passed (%.1f%%), %d skipped -> %s" % (s["passed"], s["ran"], s["pass_rate"], s["skipped"], out))
    return 0 if s["passed"] == s["ran"] else 1


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--cases", nargs="*", help="case/scenario files or directories (default evals/cases)")
    ap.add_argument("--only", help="comma-separated tools")
    ap.add_argument("--group", help="substring of the case file name (group)")
    ap.add_argument("--id", help="substring of the case id")
    ap.add_argument("--repeat", type=int, default=1)
    ap.add_argument("--model")
    ap.add_argument("--executor", choices=["fixture", "bridge"], default="fixture")
    ap.add_argument("--available", default="", help="capabilities present, e.g. hermes_task,live_site (device_ui is implied by --executor bridge)")
    ap.add_argument("--concurrency", type=int, default=3)
    ap.add_argument("--out")
    ap.add_argument("--list", action="store_true", help="list the selected cases and exit")
    args = ap.parse_args()
    if args.list:
        for c in select(args):
            print(c["id"], "|", c["_group"], "|", c.get("kind", "tool"))
        return 0
    return asyncio.run(main_async(args))


if __name__ == "__main__":
    sys.exit(main())
