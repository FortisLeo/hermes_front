"""Whose failure was it: the model, the app, the harness or the environment (quota, network, phone).

Only "model" and "app" failures say something about the bot. "environment" runs are retried and, on --resume, run again;
none of the four is ever a pass.
"""
import re

CATEGORIES = ("pass", "model", "app", "harness", "environment", "skipped")
ENVIRONMENT_RE = re.compile(r"\b(429|500|502|503|504|1011|1012|1013|401|403)\b|quota|rate.?limit|resource.?exhausted|overloaded|unavailable|"
                            r"getaddrinfo|name resolution|connection (reset|refused|aborted)|broken pipe|network is unreachable|no route to host|"
                            r"timed out (while |during )?(connecting|handshake|opening)|handshake|\bssl\b|invalidstatus|bridge unreachable|reinstalled|"
                            r"\badb\b|no devices|device offline|no gemini key|api key|eval mode|did not answer", re.I)
RETRYABLE_RE = re.compile(r"\b(429|500|502|503|504|1006|1011|1012|1013)\b|quota|rate.?limit|resource.?exhausted|overloaded|unavailable|"
                          r"connection (reset|aborted)|broken pipe|timed out|did not answer|name resolution", re.I)
RESTART_MARK = "_app_restarted"


def of_error(message):
    """The category of an exception that ended a run."""
    return "environment" if ENVIRONMENT_RE.search(message or "") else "harness"


def retryable(message):
    """Worth another attempt: transient server or network trouble. A rejected key or a bad config is not."""
    return bool(RETRYABLE_RE.search(message or "")) and not re.search(r"\b(401|403)\b|api key", message or "", re.I)


def of_result(result, calls=(), replies=()):
    """The category of a finished result (see report.finalize)."""
    if result.get("skipped"):
        return "skipped"
    if result.get("pass"):
        return "pass"
    if result.get("error"):
        return of_error(result["error"])
    if any(c.get("name") == RESTART_MARK and not c.get("injected") for c in calls):
        return "app"
    abort = result.get("abort") or {}
    kind, where = abort.get("kind"), abort.get("where")
    if kind in ("loop", "step_cap", "ended_early"):
        return "model"
    if kind == "app_restarted" or kind == "eval_off":
        return "app"
    if kind == "closed":
        return of_error(abort.get("detail", ""))
    if kind in ("stall", "timeout"):
        if where == "tool":
            return "app"
        if where == "server" or not (calls or any((r or "").strip() for r in replies)):
            return "environment"
        return "model"
    if any(not c.get("injected") and "bridge unreachable" in str((c.get("result") or {}).get("message", "")) for c in calls):
        return "environment"
    return "model"
