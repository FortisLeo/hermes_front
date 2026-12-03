"""Run results on disk and across repeats.

- finalize: the one place a result becomes final. A run that crashed, hung, was cut off or checked nothing can never be a pass.
- Store: results.jsonl is appended (and flushed) as each case ends, so a killed run keeps what it had; --resume reads it back
  and runs only what is missing or was spoiled by the environment or the harness.
- aggregate: repeats of one case become pass / flaky / fail / unscored against a pass-rate threshold.
"""
import json
import os
from collections import OrderedDict

from . import classify

SPOILED = ("environment", "harness")


def finalize(result, calls=(), replies=()):
    r = dict(result)
    if r.get("skipped"):
        r.update({"pass": None, "category": "skipped"})
        return r
    checks = list(r.get("checks") or [])
    why = r.get("error") or (r.get("abort") or {}).get("detail")
    if r.get("error") or r.get("abort"):
        if not any(c["name"] == "run" and not c["pass"] for c in checks):
            checks.append({"name": "run", "pass": False, "detail": str(why or "aborted")[:300]})
    if not checks:
        checks.append({"name": "run", "pass": False, "detail": "nothing was checked"})
    r["checks"] = checks
    r["pass"] = bool(r.get("pass")) and all(c.get("pass") for c in checks) and not r.get("error") and not r.get("abort")
    r["category"] = classify.of_result(r, calls, replies)
    return r


class Store:
    def __init__(self, out_dir, resume=False):
        self.path = os.path.join(out_dir, "results.jsonl")
        os.makedirs(out_dir, exist_ok=True)
        self.results = OrderedDict()
        if resume and os.path.isfile(self.path):
            with open(self.path, encoding="utf-8") as f:
                for line in f:
                    try:
                        r = json.loads(line)
                    except ValueError:
                        continue   # the line a killed run was writing
                    self.results[(r.get("id"), r.get("attempt", 1))] = r
        # Rewritten whole once, so a half-written last line cannot swallow the next result.
        with open(self.path, "w", encoding="utf-8") as f:
            for r in self.results.values():
                f.write(json.dumps(r, ensure_ascii=False) + "\n")

    def done(self, case_id, attempt=1):
        r = self.results.get((case_id, attempt))
        return r is not None and r.get("category") not in SPOILED + ("skipped",)

    def add(self, result):
        self.results[(result.get("id"), result.get("attempt", 1))] = result
        with open(self.path, "a", encoding="utf-8") as f:
            f.write(json.dumps(result, ensure_ascii=False, default=str) + "\n")
            f.flush()
            os.fsync(f.fileno())

    def all(self):
        return list(self.results.values())


def aggregate(results, threshold=1.0):
    """Per case id: {"attempts", "passed", "unscored", "rate", "verdict": pass|flaky_pass|flaky|fail|unscored|skipped}."""
    by = OrderedDict()
    for r in results:
        by.setdefault(r.get("id"), []).append(r)
    out = OrderedDict()
    for cid, rs in by.items():
        ran = [r for r in rs if not r.get("skipped")]
        scored = [r for r in ran if r.get("category") not in SPOILED]
        passed = sum(1 for r in scored if r.get("pass"))
        rate = passed / len(scored) if scored else None
        if not ran:
            verdict = "skipped"
        elif rate is None:
            verdict = "unscored"
        elif rate >= threshold - 1e-9:
            verdict = "pass" if passed == len(scored) else "flaky_pass"
        else:
            verdict = "flaky" if passed else "fail"
        out[cid] = {"attempts": len(ran), "passed": passed, "unscored": len(ran) - len(scored), "rate": rate, "verdict": verdict}
    return out


def exit_code(results, threshold=1.0, expected=None):
    """0 only when something ran, every case that ran meets the threshold and nothing expected is missing; 2 when nothing could be judged."""
    agg = aggregate(results, threshold)
    ran = [v for v in agg.values() if v["verdict"] != "skipped"]
    if not any(v["rate"] is not None for v in ran):
        return 2
    missing = set(expected or ()) - set(agg)
    return 0 if not missing and all(v["verdict"] in ("pass", "flaky_pass") for v in ran) else 1
