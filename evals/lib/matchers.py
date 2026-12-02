"""Argument and call matchers used by eval cases.

An argument matcher is a dict with one or more of these keys (all must hold):
  eq       equal (strings compare trimmed and case-insensitive, numbers numerically, "true"/"false" strings as booleans)
  contains case-insensitive substring (for lists and objects: of any element, or of the JSON text)
  matches  regular expression, searched case-insensitively in the value's text
  range    [lo, hi] inclusive numeric bounds; either may be null
  present  true: the argument is given (not null); false: it is absent
  oneof    equal (as eq) to one of the listed values
  not      the nested matcher must NOT hold
A bare value (not a dict) is shorthand for {"eq": value}.

Argument names may be dotted paths ("routine.trigger.event"). A string that holds JSON is parsed on the way down, because
Gemini Live sends free-form object parameters as JSON strings.

A call matcher is {"name": tool, "args": {name_or_path: matcher}}.
"""
import json
import re

_MISSING = object()
_KEYS = {"eq", "contains", "matches", "range", "present", "oneof", "not"}


def text_of(value):
    """The text a matcher searches: strings as they are, everything else as compact JSON."""
    if isinstance(value, str):
        return value
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"), sort_keys=True)


def _maybe_json(value):
    if isinstance(value, str):
        s = value.strip()
        if s[:1] in ("{", "["):
            try:
                return json.loads(s)
            except ValueError:
                return value
    return value


def get_path(args, path):
    """Value at a dotted path inside the arguments, parsing JSON strings on the way; _MISSING when absent."""
    cur = args
    for part in path.split("."):
        cur = _maybe_json(cur)
        if isinstance(cur, dict):
            if part not in cur:
                return _MISSING
            cur = cur[part]
        elif isinstance(cur, list) and part.isdigit() and int(part) < len(cur):
            cur = cur[int(part)]
        else:
            return _MISSING
    return cur


def _num(v):
    if isinstance(v, bool):
        return None
    if isinstance(v, (int, float)):
        return float(v)
    if isinstance(v, str):
        try:
            return float(v.strip())
        except ValueError:
            return None
    return None


def _bool(v):
    if isinstance(v, bool):
        return v
    if isinstance(v, str) and v.strip().lower() in ("true", "false"):
        return v.strip().lower() == "true"
    return None


def equal(expected, actual):
    if isinstance(expected, bool) or isinstance(actual, bool):
        e, a = _bool(expected), _bool(actual)
        return e is not None and e == a
    if isinstance(expected, (int, float)) and not isinstance(expected, bool):
        a = _num(actual)
        return a is not None and abs(a - float(expected)) < 1e-9
    if isinstance(expected, str) and isinstance(actual, str):
        return expected.strip().lower() == actual.strip().lower()
    if isinstance(expected, str) and isinstance(actual, (int, float)):
        e = _num(expected)
        return e is not None and abs(e - float(actual)) < 1e-9
    return _maybe_json(actual) == expected


def value_matches(matcher, value):
    """(ok, detail) for one argument matcher against a value (_MISSING when the argument is absent)."""
    if not isinstance(matcher, dict) or not (set(matcher) & _KEYS):
        matcher = {"eq": matcher}
    unknown = set(matcher) - _KEYS
    if unknown:
        return False, "unknown matcher keys %s" % sorted(unknown)
    present = value is not _MISSING and value is not None
    if "present" in matcher:
        if bool(matcher["present"]) != present:
            return False, "expected %s" % ("present" if matcher["present"] else "absent")
        if not present:
            return True, ""
    if "not" in matcher:
        ok, _ = value_matches(matcher["not"], value)
        if ok:
            return False, "must not match %s" % text_of(matcher["not"])
    checks = [k for k in ("eq", "contains", "matches", "range", "oneof") if k in matcher]
    if checks and not present:
        return False, "missing"
    for k in checks:
        m = matcher[k]
        if k == "eq" and not equal(m, value):
            return False, "%s != %s" % (text_of(value)[:80], text_of(m))
        if k == "contains":
            v = _maybe_json(value)
            if isinstance(v, list):
                ok = any(str(m).lower() in text_of(x).lower() for x in v)
            else:
                ok = str(m).lower() in text_of(v).lower()
            if not ok:
                return False, "%s does not contain %r" % (text_of(value)[:80], m)
        if k == "matches" and not re.search(m, text_of(value), re.IGNORECASE | re.DOTALL):
            return False, "%s does not match /%s/" % (text_of(value)[:80], m)
        if k == "range":
            n = _num(value)
            lo, hi = (list(m) + [None, None])[:2]
            if n is None or (lo is not None and n < lo) or (hi is not None and n > hi):
                return False, "%s not in [%s, %s]" % (text_of(value)[:40], lo, hi)
        if k == "oneof" and not any(equal(x, value) for x in m):
            return False, "%s not one of %s" % (text_of(value)[:60], text_of(m))
    return True, ""


def call_matches(matcher, call):
    """(ok, detail) for a call matcher {"name", "args"} against one call {"name", "args"}."""
    if matcher.get("name") and matcher["name"] != call.get("name"):
        return False, "name %s != %s" % (call.get("name"), matcher["name"])
    args = call.get("args") or {}
    for path, m in (matcher.get("args") or {}).items():
        ok, detail = value_matches(m, get_path(args, path))
        if not ok:
            return False, "%s.%s: %s" % (call.get("name"), path, detail)
    return True, ""


def describe(matcher):
    """Short human text for a call matcher, for reports."""
    a = matcher.get("args") or {}
    return "%s(%s)" % (matcher.get("name", "*"), ", ".join("%s~%s" % (k, text_of(v)[:40]) for k, v in a.items()))
