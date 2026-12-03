"""Reports: results.jsonl (one result per line, raw) and summary.md (pass rates by group, tool and kind, failures by category, flaky cases)."""
import json
import os
from collections import OrderedDict, defaultdict

from . import results as results_lib


def _rate(rs):
    ran = [r for r in rs if not r.get("skipped")]
    ok = sum(1 for r in ran if r.get("pass"))
    return ok, len(ran), (100.0 * ok / len(ran) if ran else 0.0)


def _pct(vals, q):
    vals = sorted(v for v in vals if isinstance(v, (int, float)))
    if not vals:
        return None
    return vals[min(len(vals) - 1, int(round(q * (len(vals) - 1))))]


def summarize(results):
    """Totals as a dict: overall, by group, by tool, by kind, milestone progress and latency."""
    by = lambda key: _grouped(results, key)
    ok, n, rate = _rate(results)
    judged = [r for r in results if r.get("category") not in results_lib.SPOILED]
    categories = defaultdict(int)
    for r in results:
        if not r.get("skipped") and not r.get("pass"):
            categories[r.get("category") or "model"] += 1
    lat = [r.get("latency", {}).get("first_output_ms") for r in results]
    ms = [r["progress"]["milestones"] for r in results if "milestones" in (r.get("progress") or {})]
    usage = defaultdict(int)
    for r in results:
        for k, v in (r.get("usage") or {}).items():
            if isinstance(v, (int, float)):
                usage[k] += v
    return {
        "passed": ok, "ran": n, "skipped": sum(1 for r in results if r.get("skipped")), "pass_rate": round(rate, 1),
        "judged_rate": round(_rate(judged)[2], 1), "judged": _rate(judged)[1], "failures_by_category": dict(categories),
        "groups": {g: _rate(rs)[:2] for g, rs in by("group").items()},
        "tools": {t: _rate(rs)[:2] for t, rs in by("tool").items()},
        "kinds": {k: _rate(rs)[:2] for k, rs in by("kind").items()},
        "milestone_mean": round(sum(ms) / len(ms), 3) if ms else None,
        "first_output_ms_p50": _pct(lat, 0.5), "first_output_ms_p90": _pct(lat, 0.9),
        "usage": dict(usage),
    }


def _grouped(results, key):
    out = OrderedDict()
    for r in sorted(results, key=lambda r: str(r.get(key) or "")):
        out.setdefault(str(r.get(key) or "-"), []).append(r)
    return out


def write_report(results, out_dir, title, threshold=1.0, write_results=True, not_run=()):
    """Writes results.jsonl (unless a results.Store keeps it) and summary.md into out_dir and returns the summary dict."""
    os.makedirs(out_dir, exist_ok=True)
    if write_results:
        with open(os.path.join(out_dir, "results.jsonl"), "w", encoding="utf-8") as f:
            for r in results:
                f.write(json.dumps(r, ensure_ascii=False, default=str) + "\n")
    s = summarize(results)
    lines = ["# %s" % title, "",
             "**%d / %d passed (%.1f%%)**, %d skipped." % (s["passed"], s["ran"], s["pass_rate"], s["skipped"]), ""]
    if s["failures_by_category"]:
        lines += ["Failures by category: " + ", ".join("%s %d" % kv for kv in sorted(s["failures_by_category"].items()))
                  + ". Leaving out runs spoiled by the environment or harness: %.1f%% of %d." % (s["judged_rate"], s["judged"]), ""]
    if not_run:
        lines += ["**Not run (%d):** %s" % (len(not_run), ", ".join(not_run[:20]) + (", ..." if len(not_run) > 20 else "")), ""]
    agg = results_lib.aggregate(results, threshold)
    repeated = {k: v for k, v in agg.items() if v["attempts"] > 1}
    if repeated:
        lines += ["## Repeats (pass-rate threshold %d%%)" % round(100 * threshold), "", "| Case | Passed | Runs | Unscored | Verdict |", "|---|---:|---:|---:|---|"]
        for cid, v in repeated.items():
            if v["verdict"] != "pass":
                lines.append("| %s | %d | %d | %d | %s |" % (cid, v["passed"], v["attempts"], v["unscored"], v["verdict"]))
        lines += ["", "%d of %d repeated cases passed every run." % (sum(v["verdict"] == "pass" for v in repeated.values()), len(repeated)), ""]
    if s["milestone_mean"] is not None:
        lines += ["Mean milestone progress: %.0f%%." % (100 * s["milestone_mean"]), ""]
    if s["first_output_ms_p50"] is not None:
        lines += ["First output latency: p50 %d ms, p90 %d ms." % (s["first_output_ms_p50"], s["first_output_ms_p90"]), ""]
    if s["usage"]:
        lines += ["Usage: " + ", ".join("%s %s" % (k, v) for k, v in sorted(s["usage"].items())), ""]
    for label, key in (("Kind", "kinds"), ("Group", "groups")):
        lines += ["| %s | Passed | Ran | Rate |" % label, "|---|---:|---:|---:|"]
        for g, (ok, n) in s[key].items():
            lines.append("| %s | %d | %d | %s |" % (g, ok, n, ("%.0f%%" % (100.0 * ok / n)) if n else "-"))
        lines.append("")
    lines += ["| Tool | Passed | Ran |", "|---|---:|---:|"]
    for t, (ok, n) in s["tools"].items():
        if n and ok < n:
            lines.append("| %s | %d | %d |" % (t, ok, n))
    lines += ["", "(Tools with every case passing are left out of this table.)", "", "## Failures", ""]
    for r in results:
        if r.get("skipped") or r.get("pass"):
            continue
        failed = "; ".join("%s: %s" % (c["name"], c.get("detail", "")) for c in r.get("checks", []) if not c.get("pass"))
        lines.append("- `%s`%s %s" % (r.get("id"), " [%s]" % r["category"] if r.get("category") else "", failed or r.get("error", "")))
        if r.get("calls_brief"):
            lines.append("  - calls: %s" % r["calls_brief"])
        if r.get("reply_brief"):
            lines.append("  - said: %s" % r["reply_brief"])
    skipped = [r for r in results if r.get("skipped")]
    if skipped:
        lines += ["", "## Skipped", ""]
        reasons = defaultdict(list)
        for r in skipped:
            reasons[r.get("skip_reason", "")].append(r.get("id"))
        for why, ids in sorted(reasons.items()):
            lines.append("- %s: %d (%s%s)" % (why, len(ids), ", ".join(ids[:6]), ", ..." if len(ids) > 6 else ""))
    with open(os.path.join(out_dir, "summary.md"), "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")
    return s
