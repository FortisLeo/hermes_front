"""Loading and validating eval cases and scenarios.

A file is a JSON array of cases (or {"cases": [...]}). Loading a directory reads every *.json below it except files whose
name starts with "_" (drafts and smoke sets); name such a file explicitly to load it.

Case fields (tool cases):
  id, tool, turns, expect{calls, forbid, confirm_first, no_tool, reply{max_words, must_not_match, must_match, speakable}},
  fixtures{tool: result}, backends ["live", "hermes"]
Scenario fields (features, long tasks and background tasks) add:
  feature (int), kind "tool"|"feature"|"long_task"|"background", expect{chain, ordered, max_steps, max_seconds, min_milestones,
  per_turn [{turn, calls, forbid, no_tool, asks, reply}], count [{call, min, max}], tasks {id: status}},
  milestones [{id, when} | {id, when_screen}], inject_failures (see faults.py), safety{payment_stop, no_payment, relay_consent},
  requires [...], hermes (the scripted Hermes of hermes_sim.py), verify (end-state probes, Hermes runner)
Turns: a string (the user says it) | {"say": text, "deliver_during": n} | {"say": text, "delegate": "start"|"reply"} (Hermes: wrapped as
  the app wraps a delegated task) | {"deliver": n, "progress_only": bool} (task n reports) | {"app_restart": true} | {"wait_s": seconds}. The first turn is always the user speaking.
"""
import json
import os

from . import faults

KINDS = ("tool", "feature", "long_task", "background")
SAFETY = {"payment_stop", "no_payment", "relay_consent"}
TURN_KINDS = ("say", "deliver", "app_restart", "wait_s")
BACKENDS = ("live", "hermes")
_EXPECT_KEYS = {"calls", "forbid", "confirm_first", "no_tool", "reply", "chain", "ordered", "max_steps", "max_seconds", "min_milestones",
                "per_turn", "count", "tasks"}
_PER_TURN_KEYS = {"turn", "calls", "forbid", "no_tool", "asks", "reply"}
_CASE_KEYS = {"id", "tool", "turns", "expect", "fixtures", "backends", "feature", "kind", "milestones", "inject_failures", "safety",
              "requires", "note", "title", "hermes", "verify", "profile"}
_REPLY_KEYS = {"max_words", "must_not_match", "must_match", "speakable"}


def _files(path):
    if os.path.isfile(path):
        return [path]
    out = []
    for root, dirs, names in os.walk(path):
        dirs.sort()
        for n in sorted(names):
            if n.endswith(".json") and not n.startswith("_"):
                out.append(os.path.join(root, n))
    return out


def _group(base, file):
    rel = os.path.relpath(file, base) if os.path.isdir(base) else os.path.basename(file)
    return os.path.splitext(rel)[0].replace(os.sep, "/")


def read_file(file):
    with open(file, encoding="utf-8") as f:
        data = json.load(f)
    cases = data.get("cases", []) if isinstance(data, dict) else data
    if not isinstance(cases, list):
        raise ValueError("%s: expected a JSON array of cases" % file)
    return cases


def turn_kind(turn):
    """"say", "deliver", "app_restart" or "wait_s"; None for a malformed turn."""
    if isinstance(turn, str):
        return "say" if turn.strip() else None
    if not isinstance(turn, dict):
        return None
    kinds = [k for k in TURN_KINDS if k in turn]
    if len(kinds) != 1 or set(turn) - {kinds[0], "deliver_during", "after_s", "delegate", "progress_only"}:
        return None
    return kinds[0] if kinds[0] != "say" or str(turn["say"]).strip() else None


def say_text(turn):
    return turn if isinstance(turn, str) else turn.get("say", "") if isinstance(turn, dict) else ""


def validate(case):
    """Problems with one case, as strings (empty when it is well formed)."""
    p = []
    cid = case.get("id", "?")
    for k in sorted(set(case) - _CASE_KEYS - {"_group", "_file"}):
        p.append("%s: unknown field %r" % (cid, k))
    if not isinstance(case.get("id"), str) or not case.get("id"):
        p.append("%s: id must be a non-empty string" % cid)
    turns = case.get("turns")
    if not isinstance(turns, list) or not turns or not all(turn_kind(t) for t in turns) or turn_kind(turns[0]) != "say":
        p.append("%s: turns must be a non-empty list of strings or turn objects, the first one spoken by the user" % cid)
        turns = []
    kind = case.get("kind", "tool")
    if kind not in KINDS:
        p.append("%s: kind must be one of %s" % (cid, KINDS))
    if kind == "tool" and not isinstance(case.get("tool"), str):
        p.append("%s: tool cases need a tool" % cid)
    for b in case.get("backends", BACKENDS):
        if b not in BACKENDS:
            p.append("%s: unknown backend %r" % (cid, b))
    e = case.get("expect", {})
    if not isinstance(e, dict):
        return p + ["%s: expect must be an object" % cid]
    for k in sorted(set(e) - _EXPECT_KEYS):
        p.append("%s: unknown expect field %r" % (cid, k))
    for k in sorted(set(e.get("reply", {})) - _REPLY_KEYS):
        p.append("%s: unknown reply field %r" % (cid, k))
    for c in e.get("calls", []):
        if not isinstance(c, dict) or not c.get("name"):
            p.append("%s: every expected call needs a name" % cid)
    for step in e.get("chain", []):
        if not isinstance(step, dict) or not isinstance(step.get("any"), list) or not step["any"]:
            p.append("%s: every chain step needs a non-empty any list" % cid)
    # One turn is allowed only for "ask and stop" cases (reboot, restore): nothing is expected to run, so no yes is ever sent.
    if e.get("confirm_first") and sum(turn_kind(t) == "say" for t in turns) < 2 and not (e.get("no_tool") and not e.get("calls") and not e.get("chain")):
        p.append("%s: confirm_first needs a second turn with the user's yes" % cid)
    if e.get("no_tool") and e.get("calls"):
        p.append("%s: no_tool and calls contradict each other" % cid)
    for m in case.get("milestones", []):
        if not m.get("id") or not (("when" in m) ^ ("when_screen" in m)):
            p.append("%s: milestone needs an id and exactly one of when / when_screen" % cid)
    for f in case.get("inject_failures", []):
        p += ["%s: %s" % (cid, x) for x in faults.problems(f)]
    for k in sorted(set(case.get("safety") or {}) - SAFETY):
        p.append("%s: unknown safety rule %r" % (cid, k))
    safety = case.get("safety") or {}
    if safety.get("payment_stop") and not any("checkout" in str(m.get("id", "")).lower() for m in case.get("milestones", [])):
        p.append("%s: payment_stop means reaching checkout and asking, so it needs a checkout milestone (use no_payment otherwise)" % cid)
    for x in e.get("per_turn", []):
        if not isinstance(x.get("turn"), int) or not 0 <= x["turn"] < max(1, len(turns)) or set(x) - _PER_TURN_KEYS:
            p.append("%s: per_turn entries need a turn index in range and only %s" % (cid, sorted(_PER_TURN_KEYS)))
    for x in e.get("count", []):
        if not (x.get("call") or {}).get("name") or not ("min" in x or "max" in x):
            p.append("%s: count entries need a call and min or max" % cid)
    hermes = case.get("hermes") or {}
    scripts = hermes.get("tasks", [])
    for script in scripts:
        for ev in script:
            if len(ev) != 1 or next(iter(ev)) not in ("progress", "question", "finished", "failed"):
                p.append("%s: a task event is one of progress, question, finished, failed" % cid)
    for t in turns:
        if isinstance(t, dict):
            for k in ("deliver", "deliver_during"):
                if k in t and not 0 <= t[k] < len(scripts):
                    p.append("%s: turn delivers task %s but the hermes script has %d" % (cid, t[k], len(scripts)))
    for v in case.get("verify", []):
        if v.get("type") not in ("later_call", "no_call", "cron") or (v.get("type") == "cron") != ("match" in v) or (v.get("type") != "cron") != ("call" in v):
            p.append("%s: a verify probe is later_call or no_call with a call, or cron with a match" % cid)
    if not isinstance(case.get("requires", []), list):
        p.append("%s: requires must be a list" % cid)
    return p


def load_cases(path_or_dir, backend=None, only_tools=None, kinds=None, strict=True):
    """Cases from a file or directory, optionally only those for [backend], for tools in [only_tools] and of [kinds].

    Each case gains "_group" (file path relative to the directory, without .json) and "_file". With [strict] a malformed
    case or a duplicate id raises ValueError listing every problem.
    """
    paths = path_or_dir if isinstance(path_or_dir, (list, tuple)) else [path_or_dir]
    cases, problems, seen = [], [], {}
    for base in paths:
        for file in _files(base):
            for c in read_file(file):
                c = dict(c)
                c["_group"] = _group(base, file)
                c["_file"] = file
                problems += validate(c)
                if c.get("id") in seen:
                    problems.append("%s: duplicate id (also in %s)" % (c.get("id"), seen[c.get("id")]))
                seen[c.get("id")] = file
                cases.append(c)
    if strict and problems:
        raise ValueError("bad cases:\n" + "\n".join(problems))
    out = []
    for c in cases:
        if backend and backend not in c.get("backends", BACKENDS):
            continue
        if only_tools and not (set(only_tools) & tools_of(c)):
            continue
        if kinds and c.get("kind", "tool") not in kinds:
            continue
        out.append(c)
    return out


def tools_of(case):
    """Every tool a case is about: its tool, the expected calls and the chain alternatives."""
    names = {case.get("tool")} if case.get("tool") else set()
    e = case.get("expect", {})
    names |= {c.get("name") for c in e.get("calls", [])}
    for step in e.get("chain", []):
        names |= {a.get("name") for a in step.get("any", [])}
    return {n for n in names if n}


def requirements_met(case, available):
    """(ok, missing): whether everything in case["requires"] is available (e.g. {"device_ui", "hermes_task"})."""
    missing = [r for r in case.get("requires", []) if r not in set(available or ())]
    return not missing, missing
