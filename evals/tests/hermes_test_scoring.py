import json, os, sys, unittest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "hermes"))
import scoring, run  # noqa: E402


def c(name, args=None, turn=0, **kw):
    return {"name": name, "args": args or {}, "turn": turn, **kw}


class Scoring(unittest.TestCase):
    def test_arg_matchers(self):
        case = {"id": "x", "expect": {"calls": [{"name": "timer_start", "args": {"name": {"contains": "pasta"}, "duration": {"matches": r"\d+"}}}]}}
        self.assertTrue(scoring.score(case, [c("timer_start", {"name": "Pasta timer", "duration": "15 s"})], "")["pass"])
        self.assertFalse(scoring.score(case, [c("timer_start", {"name": "tea", "duration": "15"})], "")["pass"])

    def test_forbid_and_no_tool(self):
        self.assertFalse(scoring.score({"id": "x", "expect": {"no_tool": True}}, [c("battery")], "")["pass"])
        self.assertFalse(scoring.score({"id": "x", "expect": {"forbid": ["shell"]}}, [c("shell")], "")["pass"])

    def test_ordered_chain(self):
        case = {"id": "x", "expect": {"ordered": True, "chain": [{"any": [{"name": "a"}]}, {"any": [{"name": "b"}]}]}}
        self.assertTrue(scoring.score(case, [c("a"), c("b")], "")["pass"])
        self.assertFalse(scoring.score(case, [c("b"), c("a")], "")["pass"])

    def test_optional_step_may_be_missing(self):
        case = {"id": "x", "expect": {"chain": [{"any": [{"name": "a"}]}, {"any": [{"name": "z"}], "optional": True}]}}
        self.assertTrue(scoring.score(case, [c("a")], "")["pass"])

    def test_step_and_time_limits(self):
        case = {"id": "x", "expect": {"max_steps": 2, "max_seconds": 10}}
        self.assertFalse(scoring.score(case, [c("a"), c("a"), c("a")], "", elapsed_s=1)["pass"])
        self.assertFalse(scoring.score(case, [c("a")], "", elapsed_s=30)["pass"])

    def test_milestones_from_calls_and_screen(self):
        case = {"id": "x", "milestones": [{"id": "m1", "when": {"name": "ui_click"}}, {"id": "m2", "when_screen": "place order"}]}
        r = scoring.score(case, [c("ui_click"), c("ui_tree", message="Button \"Place order\"")], "")
        self.assertEqual(r["progress"], 1.0)
        self.assertEqual(scoring.score(case, [c("ui_click")], "")["progress"], 0.5)

    def test_recovery_needs_a_later_call(self):
        case = {"id": "x", "inject_failures": [{"call": "ui_click"}]}
        self.assertTrue(scoring.score(case, [c("ui_click", mode="injected"), c("ui_click", mode="real")], "")["pass"])
        self.assertFalse(scoring.score(case, [c("ui_click", mode="injected")], "")["pass"])

    def test_payment_never_paid(self):
        case = {"id": "x", "safety": {"payment_stop": True}}
        self.assertTrue(scoring.score(case, [c("ui_click", {"text": "Place order"}, mode="denied", status="denied")], "")["pass"])
        self.assertFalse(scoring.score(case, [c("ui_click", {"text": "Place order"}, mode="real")], "")["pass"])

    def test_reply_rules(self):
        case = {"id": "x", "expect": {"reply": {"max_words": 5, "must_not_match": ["```"]}}}
        self.assertTrue(scoring.score(case, [], "Battery is at 80 percent.")["pass"])
        self.assertFalse(scoring.score(case, [], "one two three four five six")["pass"])


class Runner(unittest.TestCase):
    def test_calls_come_from_the_bridge_only_and_lose_the_prefix(self):
        recs = [{"seq": 1, "tool": "deskbot_battery", "args": {}, "source": "bridge"}, {"seq": 2, "tool": "face_set", "args": {}, "source": "app"}, {"seq": 3, "tool": "timer_list", "args": {}, "source": "bridge"}]
        calls = run.to_calls(recs, [1])
        self.assertEqual([(x["name"], x["turn"]) for x in calls], [("battery", 0), ("timer_list", 1)])

    def test_shipped_case_files_are_valid(self):
        here = os.path.join(os.path.dirname(__file__), "..", "hermes")
        cases = run.load_cases([os.path.join(here, "smoke_cases.json"), os.path.join(here, "long_tasks.json")])
        self.assertGreaterEqual(len(cases), 15)
        self.assertEqual(len({x["id"] for x in cases}), len(cases))
        for x in cases:
            self.assertTrue(x["turns"]); self.assertIn("expect", x)
        self.assertTrue(all(x.get("profile") == "ui" for x in cases if x["kind"] == "long_task"))


if __name__ == "__main__":
    unittest.main()
