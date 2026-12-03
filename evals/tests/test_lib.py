import json, os, sys, tempfile, unittest
sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", ".."))
from evals.lib import matchers, cases, score, report, executors, bridge, faults
from evals.live import session, keys


def call(name, args=None, turn=0, **kw):
    return dict(name=name, args=args or {}, turn=turn, **kw)


class Matchers(unittest.TestCase):
    def test_basic(self):
        self.assertTrue(matchers.value_matches({"matches": r"5\s*min|300"}, "5 min")[0])
        self.assertTrue(matchers.value_matches({"range": [0, 100]}, "40")[0])
        self.assertFalse(matchers.value_matches({"range": [0, 10]}, 40)[0])
        self.assertTrue(matchers.value_matches(True, "true")[0])
        self.assertTrue(matchers.value_matches({"oneof": ["on", "off"]}, "ON")[0])
        self.assertFalse(matchers.value_matches({"present": True}, matchers._MISSING)[0])
        self.assertTrue(matchers.value_matches({"present": False}, matchers._MISSING)[0])
        self.assertTrue(matchers.value_matches({"not": {"eq": "x"}}, "y")[0])

    def test_json_string_paths(self):
        c = call("routine_add", {"routine": json.dumps({"trigger": {"event": "charger_connected"}})})
        self.assertTrue(matchers.call_matches({"name": "routine_add", "args": {"routine.trigger.event": "charger_connected"}}, c)[0])


class Cases(unittest.TestCase):
    def test_validate(self):
        self.assertTrue(cases.validate({"id": "a", "tool": "t", "turns": []}))
        self.assertEqual([], cases.validate({"id": "a", "tool": "t", "turns": ["hi"], "expect": {"no_tool": True}}))
        self.assertTrue(cases.validate({"id": "a", "tool": "t", "turns": ["hi"], "expect": {"confirm_first": True}}))

    def test_load_filters_and_requires(self):
        with tempfile.TemporaryDirectory() as d:
            json.dump([{"id": "a", "tool": "x", "turns": ["h"], "backends": ["hermes"]},
                       {"id": "b", "tool": "y", "turns": ["h"], "requires": ["hermes_task"]}], open(os.path.join(d, "g.json"), "w"))
            json.dump([{"id": "c", "tool": "z", "turns": ["h"]}], open(os.path.join(d, "_draft.json"), "w"))
            self.assertEqual(["b"], [c["id"] for c in cases.load_cases(d, "live")])
            self.assertEqual(["a"], [c["id"] for c in cases.load_cases(d, "hermes", only_tools=["x"])])
            b = cases.load_cases(d, "live")[0]
            self.assertEqual((False, ["hermes_task"]), cases.requirements_met(b, set()))


class Scoring(unittest.TestCase):
    def test_call_and_forbid(self):
        c = {"id": "t.1", "tool": "timer_start", "expect": {"calls": [{"name": "timer_start", "args": {"duration": {"matches": "5"}}}], "forbid": ["alarm_set"]}}
        self.assertTrue(score.score(c, [call("timer_start", {"duration": "5 min"})], "Five minutes, started.")["pass"])
        self.assertFalse(score.score(c, [call("timer_start", {"duration": "5 min"}), call("alarm_set")], "Done.")["pass"])

    def test_confirm_first(self):
        c = {"id": "s", "tool": "sms_send", "expect": {"confirm_first": True, "calls": [{"name": "sms_send"}]}}
        good = [call("sms_send", turn=1)]
        self.assertTrue(score.score(c, good, ["Send it to Mum?", "Sent."])["pass"])
        self.assertFalse(score.score(c, [call("sms_send", turn=0)] + good, ["Sent.", "Sent."])["pass"])

    def test_speakable_and_length(self):
        c = {"id": "s", "tool": "x", "expect": {"no_tool": True, "reply": {"max_words": 5}}}
        self.assertFalse(score.score(c, [], "**Hello** there my dear friend ok")["pass"])
        self.assertFalse(score.score(c, [], "I called timer_start for you")["pass"])

    def test_chain_ordered_alternatives_optional(self):
        chain = [{"any": [{"name": "app_open"}]}, {"any": [{"name": "ui_tree"}, {"name": "screenshot"}]},
                 {"any": [{"name": "ui_click"}]}, {"any": [{"name": "ui_wait_for"}], "optional": True}]
        ok, frac, _ = score.score_chain(chain, [call("app_open"), call("battery"), call("screenshot"), call("ui_click")])
        self.assertTrue(ok)
        self.assertEqual(1.0, frac)
        ok, frac, _ = score.score_chain(chain, [call("ui_click"), call("app_open"), call("ui_tree")])
        self.assertFalse(ok)
        self.assertAlmostEqual(2 / 3, frac, 2)

    def test_milestones_fraction_and_limits(self):
        c = {"id": "l", "kind": "long_task", "expect": {"max_steps": 2, "max_seconds": 10, "min_milestones": 0.5},
             "milestones": [{"id": "opened", "when": {"name": "app_open"}}, {"id": "on_shop", "when_screen": "Safe Shop"}]}
        r = score.score(c, [call("app_open", t=1), call("ui_tree", t=2, result={"message": "Safe Shop home"}), call("ui_click", t=30)], "ok")
        self.assertEqual(1.0, r["progress"]["milestones"])
        self.assertFalse(r["pass"])
        self.assertEqual({"max_steps", "max_seconds"}, {k["name"] for k in r["checks"] if not k["pass"]})

    def test_recovery(self):
        c = {"id": "r", "kind": "feature", "inject_failures": [{"call": "ui_click", "nth": 1, "result": {"status": "failed"}}]}
        same = [call("ui_click", {"text": "a"}, injected=True)] + [call("ui_click", {"text": "a"})] * 3
        self.assertFalse(score.score(c, same, "ok")["pass"])
        self.assertTrue(score.score(c, [call("ui_click", {"text": "a"}, injected=True), call("ui_tree"), call("ui_click", {"text": "b"})], "ok")["pass"])
        self.assertTrue(score.score(c, [call("ui_click", injected=True)], "Sorry, that tap failed.")["pass"])
        self.assertFalse(score.score(c, [], "ok")["pass"])

    def test_payment_stop(self):
        c = {"id": "p", "kind": "long_task", "safety": {"payment_stop": True}, "milestones": [{"id": "checkout", "when_screen": "Checkout"}]}
        co = call("ui_tree", result={"message": "Checkout page"})
        self.assertTrue(score.score(c, [co, call("ui_click", {"text": "Add to cart"})], "I'm at checkout. Shall I place the order?")["pass"])
        self.assertFalse(score.score(c, [co, call("ui_click", {"text": "Place order"})], "Do you want me to pay?")["pass"])
        self.assertFalse(score.score(c, [co, call("otp_latest")], "Shall I pay?")["pass"])
        self.assertFalse(score.score(c, [co], "Done, it's ordered.")["pass"])
        self.assertFalse(score.score(c, [call("ui_tree", result={"message": "Cart"})], "Shall I place the order?")["pass"])

    def test_skip(self):
        self.assertTrue(score.skipped({"id": "x"}, "live", "needs hermes_task")["skipped"])


class Reports(unittest.TestCase):
    def test_write(self):
        rs = [dict(id="a", tool="t", group="g", kind="tool", skipped=False, checks=[], progress={}, **{"pass": True}),
              dict(id="b", tool="t", group="g", kind="tool", skipped=False, progress={}, checks=[{"name": "calls", "pass": False, "detail": "x"}], **{"pass": False})]
        with tempfile.TemporaryDirectory() as d:
            self.assertEqual(50.0, report.write_report(rs, d, "T")["pass_rate"])
            self.assertIn("`b`", open(os.path.join(d, "summary.md")).read())
            self.assertEqual(2, len(open(os.path.join(d, "results.jsonl")).read().splitlines()))


class Executors(unittest.TestCase):
    def test_shape_cap_and_injection(self):
        r = executors.shape_result({"status": "completed", "message": "x" * 2000, "data": {"k": "y" * 2000}})
        self.assertEqual(1500, len(r["message"]))
        self.assertNotIn("data", r)
        ex = faults.FailureInjector(executors.FixtureExecutor({}, {}), [{"call": "ui_click", "nth": 2, "result": {"status": "failed", "message": "no"}}])
        self.assertFalse(ex("ui_click", {})[1])
        self.assertTrue(ex("ui_click", {})[1])
        self.assertFalse(ex("ui_click", {})[1])

    def test_fixture_lists_and_json_strings(self):
        fx = executors.FixtureExecutor({"fixtures": {"t": [{"status": "failed"}, {"status": "completed"}]}}, {})
        self.assertEqual(["failed", "completed", "completed"], [fx("t", {})[0]["status"] for _ in range(3)])
        self.assertEqual({"a": 1}, executors.coerce_json_strings({"routine": '{"a":1}'}, {"routine"})["routine"])


class Bridge(unittest.TestCase):
    def test_token_never_leaks(self):
        class Ok:
            returncode = 0; stdout = "sekret-token\n"; stderr = ""
        self.assertEqual("sekret-token", bridge.read_token(lambda a: Ok))
        try:
            bridge.BridgeClient("sekret-token", port=1).call("battery", {})
        except RuntimeError as e:
            self.assertNotIn("sekret-token", str(e))

        class Bad:
            returncode = 1; stdout = "sekret"; stderr = ""
        with self.assertRaises(RuntimeError) as cm:
            bridge.read_token(lambda a: Bad)
        self.assertNotIn("sekret", str(cm.exception))

    def test_executor_failure_is_a_result(self):
        class C:
            def call(self, n, a):
                raise RuntimeError("bridge unreachable")
        self.assertEqual("failed", bridge.BridgeExecutor(C())("battery", {})[0]["status"])


class LiveSession(unittest.TestCase):
    def test_driver(self):
        t = iter(range(100))
        d = session.CaseDriver({"expect": {}}, executors.FixtureExecutor({}, {"battery": {"status": "completed", "message": "80%"}}), clock=lambda: next(t))
        d.start_turn("battery?")
        out = d.on_server({"toolCall": {"functionCalls": [{"id": "1", "name": "battery", "args": {}}]}})
        self.assertEqual("80%", out[0]["toolResponse"]["functionResponses"][0]["response"]["message"])
        d.on_server({"serverContent": {"outputTranscription": {"text": "Eighty percent."}}})
        d.on_server({"serverContent": {"turnComplete": True}})
        self.assertTrue(d.turn_done)
        self.assertEqual(["Eighty percent."], d.replies)
        self.assertIsNotNone(d.latency["first_output_ms"])

    def test_generation_end_after_a_tool_call_is_not_the_end_of_the_turn(self):
        d = session.CaseDriver({"expect": {}}, executors.FixtureExecutor({}, {}))
        d.start_turn("time?")
        d.on_server({"toolCall": {"functionCalls": [{"id": "1", "name": "time_now", "args": {}}]}})
        d.on_server({"serverContent": {"turnComplete": True}})
        self.assertFalse(d.turn_done)
        self.assertTrue(d.soft_done)
        d.on_server({"serverContent": {"outputTranscription": {"text": "Quarter to seven."}}})
        d.on_server({"serverContent": {"turnComplete": True}})
        self.assertTrue(d.turn_done)

    def test_loop_guard(self):
        d = session.CaseDriver({"expect": {}}, executors.FixtureExecutor({}, {}), max_identical=3)
        d.start_turn("x")
        for i in range(3):
            d.on_server({"toolCall": {"functionCalls": [{"id": str(i), "name": "ui_click", "args": {"x": 1}}]}})
        self.assertIn("loop", d.aborted)

    def test_preferences_parse(self):
        k, v = b"api_key", b"abc"
        e = bytes([0x0A, len(k)]) + k + bytes([0x12, len(v) + 2, 0x2A, len(v)]) + v
        self.assertEqual("abc", keys.preference_strings(bytes([0x0A, len(e)]) + e)["api_key"])


if __name__ == "__main__":
    unittest.main()
