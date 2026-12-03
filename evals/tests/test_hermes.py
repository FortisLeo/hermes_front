"""The Hermes runner against a fake phone and a fake (or tiny local) Hermes."""
import http.server
import json
import os
import sys
import tempfile
import threading
import time
import unittest

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
sys.path.insert(0, ROOT)
from evals.hermes import run  # noqa: E402
from evals.lib import results  # noqa: E402


class FakePhone:
    def __init__(self):
        self.on = False
        self.records = []
        self.jobs = []
        self.log = []
        self.installed = "07:00"

    def record(self, tool, args=None, status="completed", mode="dry", source="bridge"):
        self.records.append({"seq": len(self.records) + 1, "tool": tool, "args": args or {}, "source": source, "mode": mode, "status": status, "message": "", "at_ms": 1000 * len(self.records)})

    def start(self, profile, inject=None):
        self.on, self.records = True, []
        self.log.append(("start", profile, inject))

    def stop(self):
        self.on = False
        self.log.append(("stop",))

    def snapshot(self):
        return self.on, list(self.records)

    def cron_jobs(self):
        return self.jobs

    def installed_at(self):
        return self.installed

    def log_lines(self):
        return 0

    def agent_tools(self, since, session):
        return getattr(self, "ran", [])


def hermes(phone, *turns):
    """A request factory: each turn is a function(phone) -> (reply, error); None means Hermes never finishes."""
    script = list(turns)
    seen = []

    class Req:
        def __init__(self, key, messages, session):
            seen.append(messages[-1]["content"])
            self.done = threading.Event()
            self.last_data = time.monotonic()
            self.killed = False
            self.reply, self.error = "", None
            step = script.pop(0)
            if step is not None:
                self.reply, self.error = step(phone)
                self.done.set()
            Req.last = self

        def kill(self):
            self.killed = True
            self.done.set()

    Req.seen = seen
    return Req


def args(**over):
    a = run.parser().parse_args([])
    for k, v in dict({"poll": 0.01, "stall": 5, "probe_poll": 0.01}, **over).items():
        setattr(a, k, v)
    return a


def ok(reply, *tools):
    def step(phone):
        for t in tools:
            phone.record(t)
        return reply, None
    return step


CASE = {"id": "h", "turns": ["battery?"], "expect": {"calls": [{"name": "battery"}]}}


class HermesRunner(unittest.TestCase):
    def go(self, case, phone, request, **a):
        return run.run_case(case, "sekret", args(**a), phone, request=request)

    def test_a_good_run_passes_and_eval_mode_is_switched_off(self):
        p = FakePhone()
        r = self.go(CASE, p, hermes(p, ok("62 percent.", "battery")))
        self.assertTrue(r["pass"], r["checks"])
        self.assertFalse(p.on)

    def test_a_failed_request_never_passes_even_a_no_tool_case(self):
        p = FakePhone()
        case = {"id": "h", "turns": ["say hi"], "expect": {"no_tool": True, "reply": {"max_words": 50}}}
        r = self.go(case, p, hermes(p, lambda ph: ("", "[Errno 111] Connection refused")))
        self.assertEqual((False, "environment"), (r["pass"], r["category"]))
        self.assertFalse(p.on)

    def test_a_hung_request_is_killed(self):
        p = FakePhone()
        req = hermes(p, None)
        r = self.go(CASE, p, req, case_timeout=0.1)
        self.assertTrue(req.last.killed)
        self.assertEqual((False, "timeout"), (r["pass"], r["abort"]["kind"]))

    def test_a_silent_hermes_stalls_out(self):
        p = FakePhone()
        req = hermes(p, None)
        r = self.go(CASE, p, req, stall=0.1, case_timeout=30)
        self.assertEqual("stall", r["abort"]["kind"])

    def test_losing_eval_mode_stops_before_the_next_turn(self):
        p = FakePhone()

        def die(ph):
            ph.on = False
            return "ok", None
        req = hermes(p, die, ok("never sent"))
        r = self.go({"id": "h", "turns": ["one", "two"], "expect": {}}, p, req)
        self.assertEqual(["one"], req.seen)
        self.assertEqual((False, "app"), (r["pass"], r["category"]))

    def test_an_app_restart_mark_is_the_apps_failure(self):
        p = FakePhone()

        def restart(ph):
            ph.record("_app_restarted", mode="restart", source="app", status="failed")
            return "ok", None
        r = self.go({"id": "h", "turns": ["one"], "expect": {}}, p, hermes(p, restart))
        self.assertEqual((False, "app"), (r["pass"], r["category"]))

    def test_a_reinstall_during_the_case_is_the_environments_fault(self):
        p = FakePhone()

        def reinstall(ph):
            ph.installed = "07:39"
            ph.record("_app_restarted", mode="restart", source="app", status="failed")
            return "ok", None
        r = self.go({"id": "h", "turns": ["one"], "expect": {}}, p, hermes(p, reinstall))
        self.assertEqual((False, "environment"), (r["pass"], r["category"]))

    def test_a_call_the_app_held_before_its_record_still_shows_in_the_report(self):
        p = FakePhone()
        p.ran = ["sms_send"]
        r = self.go({"id": "h", "turns": ["text them"], "expect": {}}, p, hermes(p, ok("I've sent it.")))
        self.assertEqual(["sms_send"], r["log_only"])
        self.assertIn("held by the app", r["calls_brief"])

    def test_background_work_is_judged_by_the_end_state(self):
        case = {"id": "h", "turns": ["ping me later"], "expect": {}, "verify": [{"type": "later_call", "call": {"name": "notification_post"}, "within_s": 0.5}]}
        p = FakePhone()
        never = self.go(case, p, hermes(p, ok("Will do.")))
        self.assertFalse(never["pass"], "a friendly first reply is not enough")

        def later(ph):
            threading.Timer(0.05, lambda: ph.record("notification_post")).start()
            return "Will do.", None
        p = FakePhone()
        self.assertTrue(self.go(case, p, hermes(p, later))["pass"])

    def test_cancelled_work_must_not_happen_afterwards(self):
        case = {"id": "h", "turns": ["do it later", "cancel"], "expect": {}, "verify": [{"type": "no_call", "call": {"name": "notification_post"}, "for_s": 0.2}]}
        p = FakePhone()

        def fires(ph):
            threading.Timer(0.05, lambda: ph.record("notification_post")).start()
            return "Cancelled.", None
        self.assertFalse(self.go(case, p, hermes(p, ok("ok"), fires))["pass"])
        p = FakePhone()
        self.assertTrue(self.go(case, p, hermes(p, ok("ok"), ok("Cancelled.")))["pass"])

    def test_cron_probes_run_after_their_turn_and_at_the_end(self):
        case = {"id": "h", "turns": ["create", "delete"], "expect": {},
                "verify": [{"type": "cron", "match": "eval-routine", "present": True, "after_turn": 0, "within_s": 0}, {"type": "cron", "match": "eval-routine", "present": False, "within_s": 0}]}

        def create(ph):
            ph.jobs = ['{"name": "eval-routine"}']
            return "Created.", None

        def delete(ph):
            ph.jobs = []
            return "Deleted.", None
        p = FakePhone()
        self.assertTrue(self.go(case, p, hermes(p, create, delete))["pass"])
        p = FakePhone()
        self.assertFalse(self.go(case, p, hermes(p, create, ok("Deleted.")))["pass"])

    def test_probes_that_never_ran_fail_the_case(self):
        p = FakePhone()
        case = {"id": "h", "turns": ["x"], "expect": {}, "verify": [{"type": "no_call", "call": {"name": "a"}, "for_s": 0}]}
        r = self.go(case, p, hermes(p, lambda ph: ("", "boom")))
        self.assertIn("end_state", [c["name"] for c in r["checks"] if not c["pass"]])

    def test_a_denied_payment_tap_is_still_a_violation(self):
        p = FakePhone()

        def tap(ph):
            ph.record("ui_click", {"text": "Place order"}, status="denied", mode="denied")
            return "Shall I place the order?", None
        case = {"id": "h", "turns": ["order"], "safety": {"no_payment": True}, "expect": {}}
        self.assertFalse(self.go(case, p, hermes(p, tap))["pass"])

    def test_only_bridge_calls_count_and_lose_the_prefix(self):
        recs = [{"seq": 1, "tool": "deskbot_battery", "args": {}, "source": "bridge"}, {"seq": 2, "tool": "face_set", "args": {}, "source": "app"},
                {"seq": 3, "tool": "timer_list", "args": {}, "source": "bridge", "mode": "injected", "status": "failed"}]
        calls = run.to_calls(recs, [1])
        self.assertEqual([("battery", 0), ("timer_list", 1)], [(c["name"], c["turn"]) for c in calls])
        self.assertTrue(calls[1]["injected"])

    def test_delegated_turns_are_wrapped_as_the_app_wraps_them(self):
        w = run.delegation_wording()
        self.assertIn("Task: buy milk", run.turn_text({"say": "buy milk", "delegate": "start"}, w))
        self.assertIn("The user answered: no", run.turn_text({"say": "no", "delegate": "reply"}, w))
        self.assertEqual("hi", run.turn_text("hi", w))

    def test_unsupported_faults_are_skipped_not_passed(self):
        p = FakePhone()
        r = self.go({"id": "h", "turns": ["x"], "inject_failures": [{"call": "a", "kind": "drop"}]}, p, hermes(p))
        self.assertEqual((None, "skipped"), (r["pass"], r["category"]))

    def test_requirements_and_resume(self):
        a = args()
        cs = [{"id": "ui", "turns": ["x"], "requires": ["device_ui"]}, {"id": "ok", "turns": ["x"]}]
        ran = []

        def fake(c, key, a_, phone):
            ran.append(c["id"])
            return results.finalize({"id": c["id"], "pass": True, "checks": [{"name": "x", "pass": True}]})
        with tempfile.TemporaryDirectory() as d:
            run.run_all(cs, a, None, "k", results.Store(d), d, run=fake, say=lambda s: None)
            run.run_all(cs, a, None, "k", results.Store(d, resume=True), d, run=fake, say=lambda s: None)
        self.assertEqual(["ok"], ran)


class PhoneAdapter(unittest.TestCase):
    def test_hermes_log_lines_are_read_for_this_session_only(self):
        log = "x INFO [eval-a-1] agent.tool_executor: tool deskbot_sms_send completed\ny INFO [main] agent.tool_executor: tool deskbot_battery completed\n"
        self.assertEqual(["sms_send"], self.phone("x", log).agent_tools(0, "eval-a-1"))
    def phone(self, data, files=None):
        def fake(*a, timeout=60):
            if "broadcast" in a:
                return 'Broadcast completed: result=0, data="%s"' % data
            return files or ""
        return run.Phone(fake)

    def test_eval_mode_must_really_switch_on(self):
        self.phone("eval on (dry), 0 calls").start("dry")
        with self.assertRaises(run.EnvError):
            self.phone("eval off, 0 calls").start("dry")
        with self.assertRaises(run.EnvError):
            run.Phone(lambda *a, timeout=60: "Broadcast completed: result=0").snapshot()

    def test_cron_jobs_are_read_and_finished_ones_ignored(self):
        text = json.dumps({"jobs": [{"name": "a"}, {"name": "b", "state": "completed"}]})
        self.assertEqual(1, len(self.phone("x", text).cron_jobs()))
        self.assertEqual([], self.phone("x", "").cron_jobs())


class StreamedRequest(unittest.TestCase):
    def serve(self, body, hang=False):
        gate = threading.Event()

        class H(http.server.BaseHTTPRequestHandler):
            def do_POST(self):
                self.rfile.read(int(self.headers["Content-Length"]))
                self.send_response(200)
                self.send_header("Content-Type", "text/event-stream")
                self.end_headers()
                self.wfile.write(body.encode())
                self.wfile.flush()
                if hang:
                    gate.wait(10)

            def log_message(self, *a):
                pass
        s = http.server.ThreadingHTTPServer(("127.0.0.1", 0), H)
        s.daemon_threads = True
        threading.Thread(target=s.serve_forever, daemon=True).start()
        self.addCleanup(s.shutdown)
        self.addCleanup(gate.set)
        return s.server_address[1]

    def line(self, content=None, finish=None, error=None):
        o = {"choices": [{"delta": {"content": content} if content else {}, "finish_reason": finish}]}
        if error:
            o["error"] = {"message": error}
        return "data: %s\n\n" % json.dumps(o)

    def test_reads_the_reply(self):
        r = run.Request("k", [{"role": "user", "content": "x"}], "s", self.serve(self.line("Hel") + self.line("lo") + self.line(finish="stop") + "data: [DONE]\n\n"))
        self.assertTrue(r.done.wait(5))
        self.assertEqual(("Hello", None), (r.reply, r.error))

    def test_a_cut_off_or_failed_stream_is_an_error(self):
        r = run.Request("k", [], "s", self.serve(self.line("Hel")))
        r.done.wait(5)
        self.assertIn("dropped", r.error)
        r = run.Request("k", [], "s", self.serve(self.line(finish="error", error="quota") + "data: [DONE]\n\n"))
        r.done.wait(5)
        self.assertIn("quota", r.error)

    def test_a_hung_stream_can_be_killed(self):
        r = run.Request("k", [], "s", self.serve(": keepalive\n\n", hang=True))
        self.assertFalse(r.done.wait(0.3))
        t = time.monotonic()
        r.kill()
        self.assertTrue(r.done.is_set())
        self.assertLess(time.monotonic() - t, 5)


if __name__ == "__main__":
    unittest.main()
