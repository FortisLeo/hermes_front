"""One eval case against a Gemini Live session, as pure logic (no sockets), so it can be unit-tested.

The runner feeds every server message to CaseDriver.on_server and sends back what it returns (tool responses). The
driver records what the model said per user turn (output transcription), every tool call with its result, latencies
and token usage.
"""
import copy
import json
import time

EXPRESSIVE = {"face_set"}


def setup_message(config, model=None):
    """The setup frame the app sends (exported from the Kotlin code), with an optional model override."""
    setup = copy.deepcopy(config["setup"])
    if model:
        setup["setup"]["model"] = model if model.startswith("models/") else "models/" + model
    return setup


def turn_message(text, mode="realtime"):
    if mode == "client":
        return {"clientContent": {"turns": [{"role": "user", "parts": [{"text": text}]}], "turnComplete": True}}
    return {"realtimeInput": {"text": text}}


class CaseDriver:
    def __init__(self, case, executor, clock=time.monotonic, max_steps=None, max_identical=6):
        self.case = case
        self.executor = executor
        self.clock = clock
        e = case.get("expect", {}) or {}
        limit = max_steps if max_steps is not None else e.get("max_steps")
        self.step_cap = (limit + 3) if limit is not None else 40
        self.max_identical = max_identical
        self.turn = -1
        self.replies = []
        self.calls = []
        self.t0 = None
        self.turn_t0 = None
        self.turn_done = False
        self.soft_done = False
        self.out_since_tool = False
        self.turn_calls = 0
        self.ended = False
        self.aborted = None
        self.notes = []
        self.usage = {}
        self.latency = {"first_output_ms": None, "first_tool_ms": None, "turn_ms": []}

    def elapsed(self):
        return 0.0 if self.t0 is None else self.clock() - self.t0

    def start_turn(self, text, mode="realtime"):
        now = self.clock()
        if self.t0 is None:
            self.t0 = now
        self.turn += 1
        self.turn_t0 = now
        self.turn_done = False
        self.soft_done = False
        self.out_since_tool = False
        self.turn_calls = 0
        self.replies.append("")
        return turn_message(text, mode)

    def _mark_output(self):
        self.out_since_tool = True
        self.soft_done = False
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
                result, injected = self.executor(name, args)
                self.turn_calls += 1
                self.out_since_tool = False
                self.soft_done = False
                call = {"name": name, "args": args, "turn": self.turn, "t": round(self.elapsed(), 2), "result": result}
                if injected:
                    call["injected"] = True
                self.calls.append(call)
                responses.append({"id": fc.get("id", ""), "name": name, "response": result})
                if name == "end_conversation":
                    self.ended = True
            if responses:
                out.append({"toolResponse": {"functionResponses": responses}})
            self._guard()
        if msg.get("toolCallCancellation"):
            self.notes.append("tool call cancelled")
        if msg.get("goAway"):
            self.notes.append("goAway")
        um = msg.get("usageMetadata")
        if um:
            for k, v in um.items():
                if isinstance(v, (int, float)):
                    self.usage[k] = max(self.usage.get(k, 0), v)
        return out

    def _guard(self):
        steps = [c for c in self.calls if c["name"] not in EXPRESSIVE]
        if len(steps) > self.step_cap:
            self.aborted = "step cap: %d tool calls" % len(steps)
        if len(steps) >= self.max_identical:
            last = steps[-self.max_identical:]
            key = lambda c: (c["name"], json.dumps(c["args"], sort_keys=True))
            if len({key(c) for c in last}) == 1:
                self.aborted = "loop: %s called %d times with the same arguments" % (last[0]["name"], self.max_identical)

    def calls_brief(self):
        def one(c):
            a = ", ".join("%s=%s" % (k, json.dumps(v, ensure_ascii=False)[:40]) for k, v in (c.get("args") or {}).items())
            st = (c.get("result") or {}).get("status", "?")
            return "%s%s(%s)→%s" % ("[inj]" if c.get("injected") else "", c["name"], a, st)
        return "; ".join(one(c) for c in self.calls)[:900]
