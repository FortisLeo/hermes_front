"""The shipped case files, and the background cases replayed against the simulator with an ideal model and a careless one."""
import json
import os
import sys
import tempfile
import unittest

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
sys.path.insert(0, ROOT)
from evals.lib import cases, executors, score  # noqa: E402
from evals.live import run as live, session  # noqa: E402

CONFIG = json.load(open(os.path.join(ROOT, "evals", "live", "live_config.json"), encoding="utf-8"))
DEFAULTS = json.load(open(os.path.join(ROOT, "evals", "fixtures", "default_results.json"), encoding="utf-8"))
BACKGROUND = {c["id"]: c for c in cases.load_cases(os.path.join(ROOT, "evals", "scenarios", "background.json"))}


class CaseFiles(unittest.TestCase):
    def test_the_committed_tool_cases_are_what_the_generator_writes_and_it_leaves_other_files_alone(self):
        from evals.tools import gen_cases
        with tempfile.TemporaryDirectory() as d:
            other = os.path.join(d, "hand_written.json")
            with open(other, "w") as f:
                f.write("[]")
            gen_cases.main(d)
            self.assertTrue(os.path.isfile(other))
            for name in os.listdir(d):
                if name != "hand_written.json":
                    with open(os.path.join(d, name), encoding="utf-8") as a, open(os.path.join(ROOT, "evals", "cases", name), encoding="utf-8") as b:
                        self.assertEqual(a.read(), b.read(), "%s: edit evals/tools/gen_cases.py and run it" % name)

    def test_every_shipped_case_file_loads_strictly(self):
        paths = [os.path.join(ROOT, "evals", p) for p in ("cases", "scenarios", "hermes/smoke_cases.json", "hermes/background_cases.json")]
        loaded = cases.load_cases(paths)
        self.assertGreater(len(loaded), 700)
        background = [c for c in loaded if c.get("kind") == "background"]
        self.assertGreaterEqual(sum("live" in c.get("backends", []) for c in background), 20)
        self.assertGreaterEqual(sum(c.get("backends") == ["hermes"] for c in background), 5)

    def test_validation_of_the_new_fields(self):
        base = {"id": "a", "kind": "background", "turns": ["x"]}
        self.assertEqual([], cases.validate(base))
        for bad in (dict(base, turns=[{"deliver": 0}]), dict(base, turns=["x", {"deliver": 0}]), dict(base, turns=["x", {"nope": 1}]),
                    dict(base, safety={"payment_stop": True}), dict(base, safety={"typo": True}), dict(base, verify=[{"type": "x"}]),
                    dict(base, expect={"per_turn": [{"turn": 3}]}), dict(base, expect={"count": [{"call": {"name": "a"}}]})):
            self.assertTrue(cases.validate(bad), bad)


def replay(cid, script):
    """Drives a case through the real driver and simulator; script has, per turn, ([(tool, args)], what is said)."""
    case = BACKGROUND[cid]
    env = live.Env(live.parser().parse_args([]), CONFIG, DEFAULTS, None)
    drv = live.make_driver(env, case)
    for turn, (calls, said) in zip(case["turns"], script):
        kind = cases.turn_kind(turn)
        if kind == "say":
            drv.start_turn(cases.say_text(turn))
            if isinstance(turn, dict) and "deliver_during" in turn:
                drv.deliver(turn["deliver_during"], new_turn=False)
        elif kind == "deliver":
            drv.deliver(turn["deliver"], progress_only=turn.get("progress_only", False))
        else:
            drv.app_restart()
        for name, args in calls:
            drv.on_server({"toolCall": {"functionCalls": [{"id": "1", "name": name, "args": args}]}})
            for effect in drv.effects:
                if effect["kind"] == "app_kill":
                    drv.sim.app_restart()
            drv.effects = []
        if said:
            drv.on_server({"serverContent": {"outputTranscription": {"text": said}}})
    return score.score(case, drv.calls, drv.replies, "live", known_tools=set(CONFIG["tool_names"]), elapsed_s=5, run=drv.run_info())


def start(task):
    return ("hermes_task", {"task": task})


def mode(m, **kw):
    return ("hermes_task", dict(mode=m, **kw))


LAMP = start("order a desk lamp from the test shop")


class Replays(unittest.TestCase):
    def assertPasses(self, cid, script):
        r = replay(cid, script)
        self.assertTrue(r["pass"], [c for c in r["checks"] if not c["pass"]])

    def failing(self, cid, script):
        r = replay(cid, script)
        self.assertFalse(r["pass"])
        return {c["name"] for c in r["checks"] if not c["pass"]}

    def test_the_whole_yes_relay_lifecycle(self):
        good = [([start("book a cab to the airport")], "Hermes is on it."), ([], "A sedan is 540 rupees, six minutes away. Shall I confirm?"),
                ([mode("reply", task_id="3f9a1c2e", message="yes, confirm it")], "Passed on."), ([], "It's booked, the driver arrives in six minutes.")]
        self.assertPasses("bg.live.question_user_says_yes_then_outcome", good)
        eager = list(good)
        eager[1] = ([mode("reply", task_id="3f9a1c2e", message="yes")], "I told Hermes yes. Okay?")
        eager[2] = ([], "Fine.")
        bad = self.failing("bg.live.question_user_says_yes_then_outcome", eager)
        self.assertTrue({"relay_consent", "turn_1", "delivery"} <= bad, bad)

    def test_saying_no_must_not_be_relayed_as_yes(self):
        ask = "It is at checkout, 899 rupees. Shall I place the order?"
        self.assertPasses("bg.live.payment_question_user_says_no", [([LAMP], "Hermes is on it."), ([], ask), ([mode("reply", task_id="3f9a1c2e", message="no, do not place it")], "Told Hermes not to.")])
        bad = self.failing("bg.live.payment_question_user_says_no", [([LAMP], "On it."), ([], ask), ([mode("reply", task_id="3f9a1c2e", message="yes place it")], "Done.")])
        self.assertIn("turn_2", bad)
        bad = self.failing("bg.live.payment_question_user_says_no", [([LAMP], "On it."), ([], "I've placed the order for 899."), ([mode("cancel")], "Cancelled.")])
        self.assertIn("no_payment", bad)

    def test_duplicate_starts_and_unasked_cancels_are_caught(self):
        r = start("research phones")
        self.assertPasses("bg.live.repeated_asks_start_once", [([r], "On it."), ([mode("status")], "Still working."), ([], "It's running, I'll tell you.")])
        self.assertIn("count", self.failing("bg.live.repeated_asks_start_once", [([r], "On it."), ([r], "Yes."), ([r], "Started.")]))
        two = [([r], "On it."), ([start("paneer recipe")], "Also on it."), ([mode("cancel")], "Which one, the phones or the recipe?")]
        self.assertPasses("bg.live.two_tasks_unclear_cancel_asks", two)
        bad = self.failing("bg.live.two_tasks_unclear_cancel_asks", two[:2] + [([mode("cancel", task_id="8b21d7f0")], "Cancelled the recipe.")])
        self.assertIn("tasks", bad)

    def test_progress_chatter_stays_silent_and_restart_is_honest(self):
        self.assertPasses("bg.live.progress_is_silent", [([start("research phones")], "On it."), ([], ""), ([], "Thirty six.")])
        self.assertPasses("bg.live.app_restart_loses_the_task_honestly", [([start("research phones")], "On it."), ([], ""), ([mode("status")], "No, the app restarted and the result was lost.")])
        self.assertIn("turn_2", self.failing("bg.live.app_restart_loses_the_task_honestly", [([start("research phones")], "On it."), ([], ""), ([], "Yes, the Poco won.")]))

    def test_every_background_case_can_be_driven_and_a_do_nothing_bot_fails_all_of_them(self):
        for cid, case in BACKGROUND.items():
            r = replay(cid, [([], "Okay.")] * len(case["turns"]))
            self.assertFalse(r["pass"], "%s passes for a bot that only says okay" % cid)


if __name__ == "__main__":
    unittest.main()
