"""Runner-side tool executors: answer the model's tool calls from fixtures, inject failures, shape results like the app.

Every executor is a callable (name, args) -> result dict {"status", "message", "data"?}. Results are shaped the way
LiveToolBridge.reply shapes them on the phone: the message is cut at the cap and data is dropped when its JSON is longer
than the cap, so the model sees in an eval exactly what it would see in the app.
"""
import copy
import json
import os

LIVE_RESULT_CAP = 1500
SKILL_RESULT_CAP = 9100          # read_skill's own cap (ReadSkill.MAX_CHARS + 100)
SKILL_TEXT_CAP = 9000


def compact(value):
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"))


def shape_result(result, cap=LIVE_RESULT_CAP):
    """The response object the model receives for one call (status, capped message, data only when it fits)."""
    r = result if isinstance(result, dict) else {"status": "completed", "message": str(result)}
    out = {"status": r.get("status", "completed")}
    msg = r.get("message") or ""
    if msg:
        out["message"] = msg[:cap]
    data = r.get("data")
    if data is not None and len(compact(data)) <= cap:
        out["data"] = data
    return out


def coerce_json_strings(args, json_params):
    """Turns JSON strings back into the objects/arrays a tool expects, for the parameters the app declared as strings."""
    if not json_params:
        return dict(args or {})
    out = {}
    for k, v in (args or {}).items():
        if k in json_params and isinstance(v, str):
            try:
                parsed = json.loads(v)
                out[k] = parsed if isinstance(parsed, (dict, list)) else v
            except ValueError:
                out[k] = v
        else:
            out[k] = v
    return out


class SkillReader:
    """read_skill as the app answers it: a guide by folder id or name, tolerant of case and of the deskbot- prefix."""

    def __init__(self, skills_dir):
        self.dir = skills_dir
        self.index = {}
        if skills_dir and os.path.isdir(skills_dir):
            for sid in sorted(os.listdir(skills_dir)):
                p = os.path.join(skills_dir, sid, "SKILL.md")
                if os.path.isfile(p):
                    self.index[sid] = p

    def _name(self, path):
        with open(path, encoding="utf-8") as f:
            text = f.read()
        for line in text.splitlines()[1:12]:
            if line.startswith("name:"):
                return line.split(":", 1)[1].strip().strip("'\""), text
        return "", text

    def __call__(self, args):
        wanted = str((args or {}).get("name", "")).strip().lower()
        for sid, path in self.index.items():
            name, text = self._name(path)
            if wanted in (sid.lower(), name.lower()) or name.lower().replace("deskbot-", "") == wanted.replace("deskbot-", ""):
                body = text if len(text) <= SKILL_TEXT_CAP else text[:SKILL_TEXT_CAP] + "\n… [skill truncated]"
                return {"status": "completed", "message": body}
        avail = ", ".join(self.index)
        return {"status": "failed", "message": ("No skill '%s'. Available: %s" % (wanted, avail)) if wanted else "Give the skill name. Available: " + avail}


class FixtureExecutor:
    """Answers from the case's fixtures, then the default fixtures, then a generic success."""

    def __init__(self, case, defaults, skills=None, json_params=None):
        self.fixtures = case.get("fixtures") or {}
        self.defaults = defaults or {}
        self.skills = skills
        self.json_params = json_params or {}
        self.seen = {}

    def raw(self, name, args):
        if name in self.fixtures:
            f = self.fixtures[name]
            # A list of fixtures answers successive calls of the same tool in order (the last one repeats).
            if isinstance(f, list):
                n = self.seen.get(name, 0)
                self.seen[name] = n + 1
                return copy.deepcopy(f[min(n, len(f) - 1)])
            return copy.deepcopy(f)
        if name == "read_skill" and self.skills is not None:
            return self.skills(args)
        if name in self.defaults:
            return copy.deepcopy(self.defaults[name])
        return {"status": "completed", "message": "ok"}

    def __call__(self, name, args):
        cap = SKILL_RESULT_CAP if name == "read_skill" else LIVE_RESULT_CAP
        return shape_result(self.raw(name, coerce_json_strings(args, self.json_params.get(name))), cap), False


class FailureInjector:
    """Wraps an executor: the nth call (1-based, counted per tool) named in inject_failures gets the injected result instead.

    Returns (result, injected) like every executor here.
    """

    def __init__(self, inner, inject_failures):
        self.inner = inner
        self.plan = list(inject_failures or [])
        self.count = {}

    def __call__(self, name, args):
        n = self.count[name] = self.count.get(name, 0) + 1
        for f in self.plan:
            if f.get("call") == name and int(f.get("nth", 1)) == n:
                return shape_result(f["result"]), True
        return self.inner(name, args)
