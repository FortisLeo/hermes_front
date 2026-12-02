"""The app side of `hermes_task`, simulated for fixture runs: the same tool answers and task notes the phone gives Gemini Live.

All wording comes from live_config.json["hermes_task"], which LiveConfigExportTest generates from the Kotlin code, so it cannot
drift. What Hermes does is scripted by the case:

  "hermes": {"tasks": [ [event, ...] for the 1st task started, [...] for the 2nd ], "unavailable": "why starting fails"}
  event: {"progress": text} | {"question": text} | {"finished": text} | {"failed": reason}

A turn {"deliver": n} hands the model task n's next event (progress notes go along silently up to the next question or outcome).
Nothing can be delivered for a task that was never started, is waiting for the user's answer, or has ended: that is how a case
notices that the model did not pass an answer back.
"""
import copy
import re

from .executors import shape_result

TASK_IDS = ["3f9a1c2e", "8b21d7f0", "c4e0a913", "d5f1b24a", "e6a2c35b"]
MAX_ACTIVE = 3
OPEN = ("running", "needs_user")
SPOKEN = ("question", "finished", "failed")


def _normal(goal):
    return re.sub(r"[^\w]+|_", " ", goal.lower()).strip()


class HermesSim:
    def __init__(self, script, templates):
        script = script or {}
        self.scripts = copy.deepcopy(script.get("tasks", []))
        self.unavailable = script.get("unavailable")
        self.t = templates
        self.tasks = []

    # ---- the tool -------------------------------------------------------

    def _fill(self, key, **kw):
        text = self.t[key]
        for k, v in kw.items():
            text = text.replace("{%s}" % k, v)
        return text

    def _get(self, tid):
        return next((x for x in self.tasks if x["id"] == tid), None)

    def _open(self):
        return [x for x in self.tasks if x["status"] in OPEN]

    def _describe(self, task):
        return self._fill("describe_" + task["status"], id=task["id"], text=task["result"], goal=task["goal"])

    def handle(self, args):
        a = {k: str(v).strip() for k, v in (args or {}).items() if v is not None}
        mode, tid = a.get("mode") or "start", a.get("task_id", "")
        fail = lambda message: {"status": "failed", "message": message}
        if mode == "start":
            goal = a.get("task", "")
            if self.unavailable:
                return fail(self.unavailable)
            if not goal:
                return fail("Say what Hermes should do")
            same = next((x for x in self._open() if _normal(x["goal"]) == _normal(goal)), None)
            if same:
                return {"status": "accepted", "message": self.t["already"], "data": {"task_id": same["id"]}}
            if len(self._open()) >= MAX_ACTIVE:
                return fail("Hermes already has %d tasks running" % MAX_ACTIVE)
            n = len(self.tasks)
            task = {"id": TASK_IDS[n % len(TASK_IDS)], "goal": goal, "status": "running", "result": "", "answerable": False,
                    "script": self.scripts[n] if n < len(self.scripts) else []}
            self.tasks.append(task)
            return {"status": "accepted", "message": self.t["started"], "data": {"task_id": task["id"]}}
        if mode == "reply":
            task = self._get(tid)
            if task is None:
                return fail("No task %s" % tid)
            if task["status"] != "needs_user":
                return fail("Hermes is not waiting for an answer on %s" % tid)
            if not a.get("message"):
                return fail("Pass the user's answer in message")
            if not task["answerable"]:
                return fail(self.t["not_answered"])
            task.update(status="running", result="", answerable=False)
            return {"status": "accepted", "message": self.t["passed"], "data": {"task_id": tid}}
        if mode == "status":
            open_ = self._open()
            if not tid and len(open_) > 1:
                return {"status": "completed", "message": ". ".join("%s (job: %s)" % (self._describe(x), x["goal"][:60]) for x in open_)}
            task = self._get(tid) or (open_ or self.tasks or [None])[-1]
            return {"status": "completed", "message": self._describe(task) if task else "No Hermes tasks yet."}
        if mode == "cancel":
            open_ = self._open()
            if not tid and len(open_) > 1:
                listing = "; ".join("%s (%s)" % (x["id"], x["goal"][:60]) for x in open_)
                return fail("Several tasks are open: %s. Ask the user which one, then pass its task_id." % listing)
            task = self._get(tid or (open_[-1]["id"] if open_ else ""))
            if task is None or task["status"] not in OPEN:
                return fail(self.t["nothing_to_cancel"])
            task.update(status="cancelled", answerable=False)
            return {"status": "completed", "message": self.t["cancelled"]}
        return fail("Unknown mode '%s': use start, reply, status or cancel" % mode)

    # ---- what happens between turns -------------------------------------

    def user_spoke(self):
        for x in self.tasks:
            if x["status"] == "needs_user":
                x["answerable"] = True

    def deliver(self, index, progress_only=False):
        """(notes, why). notes: [{"kind", "id", "text", "speak"}] up to the next spoken event (or only the progress before it);
        why: set when nothing can be delivered."""
        if index >= len(self.tasks):
            return [], "task %d was never started" % index
        task = self.tasks[index]
        if task["status"] != "running":
            why = {"needs_user": "task %s is still waiting for the user's answer: it was never passed back"}.get(task["status"], "task %s is " + task["status"])
            return [], why % task["id"]
        notes = []
        while task["script"] and not (progress_only and "progress" not in task["script"][0]):
            (kind, text), = task["script"].pop(0).items()
            note = {"kind": kind, "id": task["id"], "speak": kind in SPOKEN,
                    "text": self.t["notes"][kind].replace("{id}", task["id"]).replace("{text}", text)}
            notes.append(note)
            if kind == "question":
                task.update(status="needs_user", result=text, answerable=False)
            elif kind in ("finished", "failed"):
                task.update(status="done" if kind == "finished" else "failed", result=text)
            if note["speak"]:
                break
        return notes, None if notes else "task %s has nothing left to report" % task["id"]

    def app_restart(self):
        """The app died: open tasks are reported lost, as DelegateToHermes.recover does."""
        for x in self._open():
            x.update(status="failed", result=self.t["lost"], answerable=False)

    def state(self):
        return {x["id"]: x["status"] for x in self.tasks}


class SimExecutor:
    """Answers hermes_task (and app_state's tasks section) from the simulator; everything else goes to [inner]."""

    def __init__(self, sim, inner):
        self.sim, self.inner = sim, inner

    def __call__(self, name, args):
        if name == "hermes_task":
            return shape_result(self.sim.handle(args)), False
        if name == "app_state" and (args or {}).get("section") == "tasks":
            tasks = [{"id": x["id"], "goal": x["goal"][:120], "status": x["status"].replace("_", ""), "result": x["result"][:200]} for x in self.sim.tasks[-5:]]
            return shape_result({"status": "completed", "message": "tasks", "data": {"tasks": tasks}}), False
        return self.inner(name, args)
