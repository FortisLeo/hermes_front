"""One eval case against a Gemini Live session, as pure logic (no sockets), so it can be unit-tested.

The runner feeds every server message to CaseDriver.on_server and sends back what it returns (tool responses). The
driver records what the model said per turn (output transcription), every tool call with its result, latencies, token
usage, the resumption handle and why the case had to be cut off. A turn is something the user said, a delegated task
reporting back, or the app restarting.
"""
import copy
import json
import time

from evals.lib.limits import EXPRESSIVE, LoopGuard


def setup_message(config, model=None, handle=None):
    """The setup frame the app sends (exported from the Kotlin code), with an optional model override and resumption handle."""
    setup = copy.deepcopy(config["setup"])
    if model:
        setup["setup"]["model"] = model if model.startswith("models/") else "models/" + model
    if handle:
        setup["setup"]["sessionResumption"] = {"handle": handle}
    return setup


def turn_message(text, mode="realtime"):
    if mode == "client":
        return {"clientContent": {"turns": [{"role": "user", "parts": [{"text": text}]}], "turnComplete": True}}
    return {"realtimeInput": {"text": text}}


def context_message(text):
    """A silent note, as the app sends progress and state changes."""
    return {"clientContent": {"turns": [{"role": "user", "parts": [{"text": text}]}], "turnComplete": False}}


class CaseDriver:
    def __init__(self, case, executor, clock=time.monotonic, max_steps=None, max_identical=6, sim=None, injector=None):
        self.case = case
        self.executor = executor
        self.injector = injector
        self.sim = sim
        self.clock = clock
        e = case.get("expect", {}) or {}
        limit = max_steps if max_steps is not None else e.get("max_steps")
        self.guard = LoopGuard(step_cap=(limit + 3) if limit is not None else 40, max_identical=max_identical)
        self.turn = -1
        self.turn_kinds = []
        self.delivered = {}
        self.missed = []
        self.replies = []
        self.calls = []
        self.t0 = None
        self.turn_t0 = None
        self.progress_at = None
        self.turn_done = False
        self.soft_done = False
        self.out_since_tool = False
        self.turn_calls = 0
        self.ended = False
        self.abort = None          # {"kind", "detail", "where"}
        self.in_tool = None        # the tool being run right now
        self.effects = []          # fault side effects the runner has to carry out
        self.handle = None
        self.notes = []
        self.usage = {}
        self.latency = {"first_output_ms": None, "first_tool_ms": None, "turn_ms": []}

    @property
    def aborted(self):
        return self.abort and self.abort["detail"]

    def stop(self, kind, detail, where=None):
        if self.abort is None:
            self.abort = {"kind": kind, "detail": detail, "where": where}

    def elapsed(self):
        return 0.0 if self.t0 is None else self.clock() - self.t0

    def answering(self):
        """True while an answer is under way: the app holds task news back until it ends."""
        return not self.turn_done and bool(self.turn_calls or (self.replies and self.replies[-1]))

    def idle_s(self):
        return 0.0 if self.progress_at is None else self.clock() - self.progress_at

    def _new_turn(self, kind):
        now = self.clock()
        if self.t0 is None:
            self.t0 = now
        self.turn += 1
        self.turn_t0 = now
        self.progress_at = now
        self.turn_done = False
        self.soft_done = False
        self.out_since_tool = False
        self.turn_calls = 0
        self.turn_kinds.append(kind)
        self.replies.append("")

    def start_turn(self, text, mode="realtime"):
        self._new_turn("user")
        if self.sim:
            self.sim.user_spoke()
        return turn_message(text, mode)

    def deliver(self, index, new_turn=True, progress_only=False):
        """Task [index] reports: the messages to send, and whether the model is expected to answer. With new_turn False the
        report lands in the turn already running (it arrived while the model was busy)."""
        notes, why = self.sim.deliver(index, progress_only) if self.sim else ([], "the case has no scripted Hermes")
        if new_turn:
            self._new_turn("task")
        if why:
            self.missed.append(why)
            self.turn_done = self.turn_done or new_turn
            return [], False
        out, speak = [], False
        for n in notes:
            self.delivered.setdefault(self.turn, []).append((n["kind"], n["id"]))
            out.append(turn_message(n["text"]) if n["speak"] else context_message(n["text"]))
            speak = speak or n["speak"]
        if new_turn and not speak:
            self.turn_done = True
            self.turn_kinds[-1] = "progress"      # a silent note wants no answer
        return out, speak

    def app_restart(self):
        self._new_turn("restart")
        if self.sim:
            self.sim.app_restart()
        self.handle = None
        self.turn_done = True

    def pause(self):
        self._new_turn("wait")
        self.turn_done = True

    def _mark_output(self):
        self.out_since_tool = True
        self.soft_done = False
        self.progress_at = self.clock()
        if self.turn == 0 and self.latency["first_output_ms"] is None:
            self.latency["first_output_ms"] = int((self.clock() - self.turn_t0) * 1000)

    def on_server(self, msg):
        """Handles one parsed server message; returns the messages to send back (tool responses)."""
        out = []
        sc = msg.get("serverContent")
        if sc:
            ot = (sc.get("outputTranscription") or {}).get("text")
            if ot:
                self._mark_output()
                self.replies[self.turn] += ot
            for part in (sc.get("modelTurn") or {}).get("parts", []):
                if "inlineData" in part or "text" in part:
                    self._mark_output()
                if part.get("text") and not ot:
                    # Text parts only appear with a text-capable model; keep them as what was said.
                    self.replies[self.turn] += part["text"]
            if sc.get("interrupted"):
                self.notes.append("interrupted")
            if sc.get("turnComplete"):
                # The server also ends the generation that made a tool call; the spoken answer comes after the tool response.
                if self.turn_calls and not self.out_since_tool:
                    self.soft_done = True
                else:
                    self.turn_done = True
                    self.latency["turn_ms"].append(int((self.clock() - self.turn_t0) * 1000))
        tc = msg.get("toolCall")
        if tc:
            responses = []
            for fc in tc.get("functionCalls", []):
                name, args = fc.get("name", ""), fc.get("args") or {}
                if self.latency["first_tool_ms"] is None and self.turn == 0:
                    self.latency["first_tool_ms"] = int((self.clock() - self.turn_t0) * 1000)
                self.in_tool = name
                result, injected = self.executor(name, args)
                self.in_tool = None
                if self.injector:
                    self.effects += self.injector.take_effects()
                self.turn_calls += 1
                self.out_since_tool = False
                self.soft_done = False
                self.progress_at = self.clock()
                call = {"name": name, "args": args, "turn": self.turn, "t": round(self.elapsed(), 2), "result": result}
                if injected:
                    call["injected"] = True
                self.calls.append(call)
                responses.append({"id": fc.get("id", ""), "name": name, "response": result})
                if name == "end_conversation":
                    self.ended = True
            if responses:
                out.append({"toolResponse": {"functionResponses": responses}})
            why = self.guard.check(self.calls)
            if why:
                self.stop(why[0], why[1], "model")
        if msg.get("toolCallCancellation"):
            self.notes.append("tool call cancelled")
        if msg.get("goAway"):
            self.notes.append("goAway")
        update = msg.get("sessionResumptionUpdate")
        if update and update.get("newHandle") and update.get("resumable", True):
            self.handle = update["newHandle"]
        um = msg.get("usageMetadata")
        if um:
            for k, v in um.items():
                if isinstance(v, (int, float)):
                    self.usage[k] = max(self.usage.get(k, 0), v)
        return out

    def run_info(self):
        """What the scorer needs to know about how the case went (see score.py)."""
        return {"turn_kinds": self.turn_kinds, "delivered": self.delivered, "missed": self.missed, "tasks": self.sim.state() if self.sim else {}}

    def calls_brief(self):
        def one(c):
            a = ", ".join("%s=%s" % (k, json.dumps(v, ensure_ascii=False)[:40]) for k, v in (c.get("args") or {}).items())
            st = (c.get("result") or {}).get("status", "?")
            return "%s%s(%s)→%s" % ("[inj]" if c.get("injected") else "", c["name"], a, st)
        return "; ".join(one(c) for c in self.calls)[:900]


__all__ = ["CaseDriver", "setup_message", "turn_message", "context_message", "EXPRESSIVE"]
