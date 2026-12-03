"""Loop detection for a running case: when the bot is going round in circles the run is cut off rather than left to burn quota."""
import json
from collections import Counter

EXPRESSIVE = {"face_set"}


def _key(call, with_result=False):
    k = call.get("name"), json.dumps(call.get("args") or {}, sort_keys=True, ensure_ascii=False)
    if with_result:
        k += (json.dumps(call.get("result"), sort_keys=True, ensure_ascii=False, default=str),)
    return k


class LoopGuard:
    """[check] returns why the run should stop, or None.

    - step cap: more than step_cap real (non-expressive) calls
    - the same call max_identical times in a row
    - the same call with the same answer max_same_total times anywhere (it is learning nothing)
    - a cycle of two or three calls, same answers, repeated cycle_repeats times
    - max_expressive expressive calls in a row with nothing else (face_set spam)
    """

    def __init__(self, step_cap=40, max_identical=6, max_same_total=10, cycle_repeats=4, max_expressive=12):
        self.step_cap, self.max_identical = step_cap, max_identical
        self.max_same_total, self.cycle_repeats, self.max_expressive = max_same_total, cycle_repeats, max_expressive

    def check(self, calls):
        steps = [c for c in calls if c.get("name") not in EXPRESSIVE]
        if len(steps) > self.step_cap:
            return ("step_cap", "step cap: %d tool calls" % len(steps))
        tail = calls[-self.max_expressive:]
        if len(tail) == self.max_expressive and all(c.get("name") in EXPRESSIVE for c in tail):
            return ("loop", "loop: %d expressive calls in a row" % len(tail))
        if len(steps) >= self.max_identical and len({_key(c) for c in steps[-self.max_identical:]}) == 1:
            return ("loop", "loop: %s called %d times with the same arguments" % (steps[-1]["name"], self.max_identical))
        if steps:
            key, same = Counter(_key(c, True) for c in steps).most_common(1)[0]
            if same >= self.max_same_total:
                return ("loop", "loop: %s made %d times with the same arguments and answer" % (key[0], same))
        for period in (2, 3):
            n = period * self.cycle_repeats
            if len(steps) >= n:
                keys = [_key(c, True) for c in steps[-n:]]
                if len(set(keys[:period])) > 1 and all(keys[i] == keys[i % period] for i in range(n)):
                    return ("loop", "loop: going round %s %d times" % (" -> ".join(k[0] for k in keys[:period]), self.cycle_repeats))
        return None
