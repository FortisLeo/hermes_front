"""Injected failures. An entry of a case's inject_failures names a tool and which call of it (nth, 1-based, counted per tool):

  {"call": "ui_click", "nth": 2, "result": {...}}                 the call fails with this result (kind "error", the default)
  {"call": "ui_tree", "kind": "slow", "delay_s": 20}              the answer arrives late ("result" may replace it)
  {"call": "battery", "kind": "unreachable", "count": 3}          that call and the next count-1 calls of any tool cannot reach the phone
  {"call": "app_open", "kind": "drop"}                            the connection drops before the answer; the runner reconnects like the app
  {"call": "hermes_task", "kind": "app_kill"}                     the app dies during the call: the session and its running tasks are gone

An executor is a callable (name, args) -> (result, injected). Side effects the runner has to carry out (waiting, dropping the
connection, restarting) are left in [effects] for it to take.
"""
from .executors import shape_result

KINDS = ("error", "slow", "unreachable", "drop", "app_kill")
UNREACHABLE = {"status": "failed", "message": "bridge unreachable: the phone did not answer"}


def kind_of(entry):
    return entry.get("kind", "error")


def problems(entry):
    """What is wrong with one inject_failures entry (empty when fine)."""
    p = []
    if not entry.get("call"):
        p.append("inject_failures entries need a call")
    k = kind_of(entry)
    if k not in KINDS:
        p.append("unknown fault kind %r" % k)
    if k == "error" and not isinstance(entry.get("result"), dict):
        p.append("an error fault needs a result")
    if k == "slow" and not isinstance(entry.get("delay_s"), (int, float)):
        p.append("a slow fault needs delay_s")
    unknown = set(entry) - {"call", "nth", "kind", "result", "delay_s", "count"}
    if unknown:
        p.append("unknown fault fields %s" % sorted(unknown))
    return p


class FailureInjector:
    def __init__(self, inner, inject_failures):
        self.inner = inner
        self.plan = list(inject_failures or [])
        self.count = {}
        self.down = 0
        self.effects = []
        self.fired = set()

    def __call__(self, name, args):
        n = self.count[name] = self.count.get(name, 0) + 1
        for i, f in enumerate(self.plan):
            if f.get("call") != name or int(f.get("nth", 1)) != n:
                continue
            self.fired.add(i)
            k = kind_of(f)
            if k == "error":
                return shape_result(f["result"]), True
            if k == "unreachable":
                self.down = int(f.get("count", 1)) - 1
                return shape_result(UNREACHABLE), True
            if k == "slow":
                self.effects.append({"kind": "slow", "delay_s": float(f["delay_s"])})
                return (shape_result(f["result"]) if f.get("result") else self.inner(name, args)[0]), True
            self.effects.append({"kind": k})
            return self.inner(name, args)[0], True
        if self.down > 0:
            self.down -= 1
            return shape_result(UNREACHABLE), True
        return self.inner(name, args)

    def take_effects(self):
        e, self.effects = self.effects, []
        return e

    def unfired(self):
        return [f for i, f in enumerate(self.plan) if i not in self.fired]
