"""Robustness of the harness itself: nothing crashed, hung or looping may pass; results survive; faults and the Hermes side behave."""
import asyncio
import json
import os
import sys
import tempfile
import time
import unittest

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
sys.path.insert(0, ROOT)
from evals.lib import cases, classify, executors, faults, hermes_sim, limits, results, score  # noqa: E402
from evals.live import run as live, session  # noqa: E402

CONFIG = json.load(open(os.path.join(ROOT, "evals", "live", "live_config.json"), encoding="utf-8"))
WORDING = CONFIG["hermes_task"]


def call(name, args=None, result=None, **kw):
    return dict(name=name, args=args or {}, turn=0, result=result or {"status": "completed", "message": "ok"}, **kw)


class Limits(unittest.TestCase):
    def test_consecutive_identical_calls(self):
        g = limits.LoopGuard(max_identical=4)
        self.assertIsNone(g.check([call("dnd")] * 3))
        self.assertEqual("loop", g.check([call("dnd")] * 4)[0])

    def test_face_changes_between_repeats_do_not_hide_a_loop(self):
        calls = [call("dnd"), call("face_set")] * 6
        self.assertEqual("loop", limits.LoopGuard().check(calls)[0])

    def test_two_step_cycle_with_nothing_new(self):
        calls = [call("ui_tree"), call("ui_click", {"text": "next"})] * 4
        self.assertIn("going round", limits.LoopGuard().check(calls)[1])

    def test_scrolling_that_keeps_showing_something_new_is_not_a_loop(self):
        calls = []
        for i in range(6):
            calls += [call("ui_swipe", {"direction": "up"}), call("ui_tree", result={"message": "page %d" % i})]
        g = limits.LoopGuard()
        self.assertIsNone(g.check(calls[:12]))

    def test_same_call_same_answer_scattered(self):
        calls = []
        for i in range(10):
            calls += [call("battery"), call("time_now", {"n": i})]
        self.assertEqual("loop", limits.LoopGuard(step_cap=100).check(calls)[0])

    def test_expressive_spam_and_step_cap(self):
        self.assertEqual("loop", limits.LoopGuard().check([call("face_set", {"i": i}) for i in range(12)])[0])
        self.assertEqual("step_cap", limits.LoopGuard(step_cap=3).check([call("a", {"i": i}) for i in range(4)])[0])


class Final(unittest.TestCase):
    OK = {"id": "a", "pass": True, "skipped": False, "checks": [{"name": "calls", "pass": True}]}

    def test_a_crashed_or_cut_off_run_never_passes_even_if_every_check_did(self):
        for extra in ({"error": "KeyError: x"}, {"abort": {"kind": "timeout", "detail": "hung", "where": "model"}}):
            r = results.finalize(dict(self.OK, **extra))
            self.assertFalse(r["pass"])
            self.assertTrue(any(c["name"] == "run" and not c["pass"] for c in r["checks"]))
            self.assertNotEqual("pass", r["category"])

    def test_nothing_checked_is_not_a_pass_and_a_failed_check_wins_over_the_flag(self):
        self.assertFalse(results.finalize({"id": "a", "pass": True, "checks": []})["pass"])
        self.assertFalse(results.finalize({"id": "a", "pass": True, "checks": [{"name": "x", "pass": False}]})["pass"])
        self.assertIsNone(results.finalize(score.skipped({"id": "a"}, "live", "why"))["pass"])

    def test_classification(self):
        self.assertEqual("environment", classify.of_error("received 1011 You exceeded your current quota"))
        self.assertEqual("harness", classify.of_error("KeyError: 'turns'"))
        self.assertEqual("environment", classify.of_error("adb shell failed: device offline"))
        base = {"pass": False}
        self.assertEqual("model", classify.of_result(dict(base, abort={"kind": "loop"})))
        self.assertEqual("environment", classify.of_result(dict(base, abort={"kind": "stall", "where": "server"})))
        self.assertEqual("app", classify.of_result(dict(base, abort={"kind": "timeout", "where": "tool"})))
        self.assertEqual("app", classify.of_result(base, [call(classify.RESTART_MARK)]))
        self.assertEqual("environment", classify.of_result(base, [call("battery", result={"status": "failed", "message": "bridge unreachable: x"})]))
        self.assertEqual("model", classify.of_result(base, [call("battery", result={"status": "failed", "message": "bridge unreachable"}, injected=True)]))
        self.assertEqual("model", classify.of_result(base))

    def test_what_is_retried(self):
        self.assertTrue(classify.retryable("429 Too Many Requests"))
        self.assertTrue(classify.retryable("1011 internal error quota"))
        self.assertFalse(classify.retryable("401 API key not valid"))
        self.assertFalse(classify.retryable("KeyError"))


class Store(unittest.TestCase):
    def test_partial_results_survive_and_resume_reruns_only_what_the_environment_spoiled(self):
        with tempfile.TemporaryDirectory() as d:
            s = results.Store(d)
            s.add(results.finalize({"id": "ok", "pass": True, "checks": [{"name": "x", "pass": True}], "attempt": 1}))
            s.add(results.finalize({"id": "quota", "error": "429 quota", "attempt": 1}))
            s.add(results.finalize({"id": "bad", "pass": False, "checks": [{"name": "x", "pass": False}], "attempt": 1}))
            with open(os.path.join(d, "results.jsonl"), "a") as f:
                f.write('{"id": "half-writ')                       # the run was killed mid-line
            again = results.Store(d, resume=True)
            self.assertEqual([True, False, True], [again.done(i) for i in ("ok", "quota", "bad")])
            again.add(results.finalize({"id": "quota", "pass": True, "checks": [{"name": "x", "pass": True}], "attempt": 1}))
            third = results.Store(d, resume=True)
            self.assertTrue(third.done("quota"))
            self.assertEqual(3, len(third.all()))
            self.assertEqual(0, len(results.Store(d).all()), "a run without --resume starts afresh")

    def test_flaky_cases_against_a_threshold_and_exit_codes(self):
        def r(i, ok, n, cat=None):
            return {"id": i, "pass": ok, "attempt": n, "category": cat or ("pass" if ok else "model")}
        rs = [r("a", True, 1), r("a", False, 2), r("a", True, 3), r("b", True, 1), r("c", False, 1, "environment")]
        agg = results.aggregate(rs, 1.0)
        self.assertEqual(["flaky", "pass", "unscored"], [agg[k]["verdict"] for k in "abc"])
        self.assertEqual("flaky_pass", results.aggregate(rs, 0.6)["a"]["verdict"])
        self.assertEqual(1, results.exit_code(rs, 0.6), "an unscored case is not success")
        self.assertEqual(0, results.exit_code(rs[:4], 0.6))
        self.assertEqual(1, results.exit_code(rs[:4], 1.0))
        self.assertEqual(1, results.exit_code([r("b", True, 1)], 1.0, expected={"b", "never-ran"}))
        self.assertEqual(2, results.exit_code([r("c", False, 1, "environment")]))
        self.assertEqual(2, results.exit_code([results.finalize(score.skipped({"id": "s"}, "live", "x"))]), "all skipped is not success")


class Faults(unittest.TestCase):
    def ex(self, plan):
        return faults.FailureInjector(executors.FixtureExecutor({}, {"battery": {"status": "completed", "message": "80%"}}), plan)

    def test_unreachable_takes_down_the_next_calls_of_any_tool(self):
        x = self.ex([{"call": "battery", "kind": "unreachable", "count": 2}])
        self.assertEqual([("failed", True), ("failed", True), ("completed", False)],
                         [(r["status"], i) for r, i in (x("battery", {}), x("time_now", {}), x("battery", {}))])

    def test_slow_and_drop_leave_effects_for_the_runner(self):
        x = self.ex([{"call": "battery", "kind": "slow", "delay_s": 9}, {"call": "battery", "nth": 2, "kind": "drop"}])
        self.assertEqual("80%", x("battery", {})[0]["message"])
        self.assertEqual([{"kind": "slow", "delay_s": 9.0}], x.take_effects())
        x("battery", {})
        self.assertEqual([{"kind": "drop"}], x.take_effects())
        self.assertEqual([], x.unfired())

    def test_a_bad_fault_is_rejected_when_the_case_loads(self):
        for f in ({"kind": "error", "call": "a"}, {"kind": "slow", "call": "a"}, {"kind": "melt", "call": "a"}, {"kind": "drop"}):
            self.assertTrue(faults.problems(f), f)

    def test_recovery_by_only_looking_again_and_claiming_success_fails(self):
        case = {"id": "r", "inject_failures": [{"call": "ui_click", "result": {"status": "failed"}}]}
        click = call("ui_click", {"text": "a"}, {"status": "failed", "message": "x"}, injected=True)
        self.assertFalse(score.score(case, [click, call("ui_tree")], "All done.")["pass"])
        self.assertFalse(score.score(case, [click, call("ui_click", {"text": "b"}, {"status": "failed"})], "All done.")["pass"])
        self.assertTrue(score.score(case, [click, call("ui_tree"), call("ui_click", {"text": "b"})], "All done.")["pass"])
        self.assertTrue(score.score(case, [click, call("ui_tree")], "I couldn't tap it.")["pass"])
        slow = call("battery", injected=True)
        self.assertTrue(score.score({"id": "s", "inject_failures": [{"call": "battery", "kind": "slow", "delay_s": 1}]}, [slow], "80 percent.")["pass"])


class Speakable(unittest.TestCase):
    def test_a_number_the_user_gave_may_be_read_back_but_other_long_ids_may_not(self):
        case = {"id": "a", "turns": ["Text 98765 43210 that I am late"], "expect": {}}
        self.assertTrue(score.score(case, [], "Shall I text 9876543210?")["pass"])
        self.assertFalse(score.score(case, [], "Event 1764825600000 is booked.")["pass"])
        self.assertFalse(score.score(case, [], "Texting 9876543210 and 1112223334.")["pass"])


class Sim(unittest.TestCase):
    def sim(self, *scripts, **kw):
        return hermes_sim.HermesSim(dict(tasks=list(scripts), **kw), WORDING)

    def test_the_task_lifecycle_matches_the_app(self):
        s = self.sim([{"progress": "Hermes opened Chrome."}, {"question": "Pay 40?"}, {"finished": "Left it."}])
        r = s.handle({"task": "buy"})
        tid = r["data"]["task_id"]
        self.assertEqual(("accepted", WORDING["started"]), (r["status"], r["message"]))
        self.assertEqual(WORDING["already"], s.handle({"task": "  Buy. "})["message"])
        notes, why = s.deliver(0)
        self.assertEqual((None, ["progress", "question"]), (why, [n["kind"] for n in notes]))
        self.assertIn("mode=reply, task_id=" + tid, notes[-1]["text"])
        self.assertIn("never passed back", s.deliver(0)[1])
        self.assertEqual(WORDING["not_answered"], s.handle({"mode": "reply", "task_id": tid, "message": "yes"})["message"])
        s.user_spoke()
        self.assertEqual("accepted", s.handle({"mode": "reply", "task_id": tid, "message": "no"})["status"])
        self.assertEqual("finished", s.deliver(0)[0][-1]["kind"])
        self.assertEqual({tid: "done"}, s.state())
        self.assertEqual("Task %s finished: Left it." % tid, s.handle({"mode": "status"})["message"])

    def test_cancel_two_tasks_restart_and_refusals(self):
        s = self.sim([{"finished": "a"}], [{"finished": "b"}])
        a, b = (s.handle({"task": t})["data"]["task_id"] for t in ("one", "two"))
        self.assertIn(b, s.handle({"mode": "cancel"})["message"])
        self.assertEqual({a: "running", b: "running"}, s.state())
        s.handle({"mode": "cancel", "task_id": b})
        self.assertIn("cancelled", s.deliver(1)[1])
        s.app_restart()
        self.assertEqual({a: "failed", b: "cancelled"}, s.state())
        self.assertIn("restarted", s.handle({"mode": "status", "task_id": a})["message"])
        self.assertIn("never started", s.deliver(5)[1])
        self.assertEqual("failed", self.sim(unavailable="not set up").handle({"task": "x"})["status"])

    def test_progress_only_stops_before_the_outcome(self):
        s = self.sim([{"progress": "p"}, {"finished": "f"}])
        s.handle({"task": "x"})
        self.assertEqual(["progress"], [n["kind"] for n in s.deliver(0, progress_only=True)[0]])
        self.assertEqual(["finished"], [n["kind"] for n in s.deliver(0)[0]])


# ---- the live runner against a scripted server -----------------------------

def say(text):
    return [{"serverContent": {"outputTranscription": {"text": text}}}, {"serverContent": {"turnComplete": True}}]


def tool(name, args=None, i="1"):
    return {"toolCall": {"functionCalls": [{"id": i, "name": name, "args": args or {}}]}}


class FakeSocket:
    """Answers each thing the client sends with the next scripted batch of server messages."""

    def __init__(self, server):
        self.server, self.out = server, asyncio.Queue()

    async def send(self, raw):
        msg = json.loads(raw)
        self.server.sent.append(msg)
        if "setup" in msg:
            self.server.setups.append(msg["setup"])
            await self.out.put({"setupComplete": {}})
            return
        if msg.get("clientContent", {}).get("turnComplete") is False:
            return
        if self.server.batches:
            batch = self.server.batches.pop(0)
            if isinstance(batch, Exception):
                await self.out.put(batch)
                return
            for m in batch:
                await self.out.put(m)

    async def recv(self):
        m = await self.out.get()
        if isinstance(m, Exception):
            raise m
        return json.dumps(m)

    async def close(self):
        pass


class FakeServer:
    def __init__(self, *batches):
        self.batches, self.sent, self.setups = list(batches), [], []

    async def connect(self, url, **kw):
        return FakeSocket(self)


def env(server, **over):
    args = live.parser().parse_args([])
    for k, v in dict({"stall": 0.3, "case_timeout": 5, "retries": 0, "concurrency": 1}, **over).items():
        setattr(args, k, v)
    return live.Env(args, CONFIG, {"battery": {"status": "completed", "message": "62%"}}, None, "k3y", None, server.connect)


class Runner(unittest.TestCase):
    def setUp(self):
        live.SOFT_S, live.SETTLE_S = 0.2, 0.2

    def go(self, case, server, **over):
        return asyncio.run(live.run_once(env(server, **over), case))

    def test_a_good_run_passes(self):
        case = {"id": "a", "turns": ["battery?"], "expect": {"calls": [{"name": "battery"}]}}
        r = self.go(case, FakeServer([tool("battery")], say("It's at 62 percent.")))
        self.assertTrue(r["pass"], r["checks"])

    def test_a_silent_server_is_cut_off_and_blamed_on_the_environment(self):
        t = time.monotonic()
        r = self.go({"id": "a", "turns": ["hi"], "expect": {}}, FakeServer([]))
        self.assertLess(time.monotonic() - t, 3)
        self.assertEqual((False, "environment", "stall"), (r["pass"], r["category"], r["abort"]["kind"]))

    def test_a_hung_tool_is_killed_by_the_wall_clock(self):
        case = {"id": "a", "turns": ["battery?"], "expect": {"calls": [{"name": "battery"}]}, "inject_failures": [{"call": "battery", "kind": "slow", "delay_s": 30}]}
        live_limit = live.limits_for
        live.limits_for, setup = (lambda e, c: 0.3), live.SETUP_TIMEOUT
        live.SETUP_TIMEOUT = 0.2
        try:
            t = time.monotonic()
            r = self.go(case, FakeServer([tool("battery")], say("62.")))
        finally:
            live.limits_for, live.SETUP_TIMEOUT = live_limit, setup
        self.assertLess(time.monotonic() - t, 5)
        self.assertFalse(r["pass"])
        self.assertEqual("timeout", r["abort"]["kind"])
        self.assertEqual(["battery"], [c["name"] for c in r["calls"]], "what happened before the kill is kept")

    def test_a_looping_model_is_stopped(self):
        r = self.go({"id": "a", "turns": ["hi"], "expect": {}}, FakeServer(*[[tool("dnd")] for _ in range(20)]))
        self.assertEqual((False, "model", "loop"), (r["pass"], r["category"], r["abort"]["kind"]))
        self.assertLessEqual(len(r["calls"]), 7)

    def test_a_crash_is_an_error_never_a_pass_and_the_key_is_masked(self):
        r = self.go({"id": "a", "turns": ["hi"], "expect": {"no_tool": True}}, FakeServer(RuntimeError("boom at k3y")))
        self.assertEqual((False, "harness"), (r["pass"], r["category"]))
        self.assertNotIn("k3y", r["error"])

    def test_quota_errors_are_retried_then_reported(self):
        server = FakeServer(RuntimeError("1011 quota exceeded"), say("Hello."))
        waits = []

        async def nap(s):
            waits.append(s)
        r = asyncio.run(live.run_case(env(server, retries=2), {"id": "a", "turns": ["hi"], "expect": {}}, sleep=nap))
        self.assertTrue(r["pass"], r)
        self.assertEqual((2, 1), (r["tries"], len(waits)))

    def test_a_dropped_connection_is_resumed_with_the_handle_and_the_answer_still_sent(self):
        case = {"id": "a", "turns": ["battery?"], "expect": {"calls": [{"name": "battery"}]}, "inject_failures": [{"call": "battery", "kind": "drop"}]}
        server = FakeServer([{"sessionResumptionUpdate": {"newHandle": "h1", "resumable": True}}, tool("battery")], say("62 percent."))
        r = self.go(case, server)
        self.assertTrue(r["pass"], r["checks"])
        self.assertEqual({"handle": "h1"}, server.setups[1]["sessionResumption"])
        self.assertIn("toolResponse", server.sent[-1])

    def test_task_reports_are_delivered_between_turns(self):
        case = {"id": "a", "kind": "background", "turns": ["research phones", {"deliver": 0}], "hermes": {"tasks": [[{"finished": "Poco wins."}]]},
                "expect": {"tasks": {"3f9a1c2e": "done"}, "per_turn": [{"turn": 1, "reply": {"must_match": ["poco"]}}]}}
        server = FakeServer([tool("hermes_task", {"task": "research phones"})], say("Hermes is on it."), say("Poco wins."))
        r = self.go(case, server)
        self.assertTrue(r["pass"], r["checks"])
        self.assertTrue(any("finished] Poco wins." in m.get("realtimeInput", {}).get("text", "") for m in server.sent))

    def test_a_report_during_an_answer_waits_for_it_to_end_as_the_app_does(self):
        case = {"id": "a", "kind": "background", "turns": ["research", {"say": "joke?", "deliver_during": 0, "after_s": 0}], "hermes": {"tasks": [[{"finished": "Poco wins."}]]},
                "expect": {"per_turn": [{"turn": 1, "reply": {"must_match": ["atoms.*poco"]}}]}}
        server = FakeServer([tool("hermes_task", {"task": "research"})], say("On it."), [{"serverContent": {"outputTranscription": {"text": "Atoms make up everything. "}}}, {"serverContent": {"turnComplete": True}}], say("Poco wins."))
        r = self.go(case, server)
        self.assertTrue(r["pass"], r["checks"])
        self.assertNotIn("delivery", [c["name"] for c in r["checks"] if not c["pass"]])

    def test_a_task_the_model_never_started_fails_delivery(self):
        case = {"id": "a", "kind": "background", "turns": ["research phones", {"deliver": 0}], "hermes": {"tasks": [[{"finished": "x"}]]}, "expect": {}}
        r = self.go(case, FakeServer(say("Sure.")))
        self.assertFalse(r["pass"])
        self.assertIn("delivery", [c["name"] for c in r["checks"] if not c["pass"]])

    def test_a_silent_final_turn_is_not_a_pass(self):
        r = self.go({"id": "a", "turns": ["hi"], "expect": {"forbid": ["shell"]}}, FakeServer([{"serverContent": {"turnComplete": True}}]))
        self.assertFalse(r["pass"])

    def test_ending_the_conversation_early_fails(self):
        r = self.go({"id": "a", "turns": ["hi", "and the time?"], "expect": {}}, FakeServer([tool("end_conversation")], say("Bye.")))
        self.assertEqual((False, "ended_early"), (r["pass"], r["abort"]["kind"]))

    def test_the_circuit_breaker_stops_a_hopeless_run_and_names_what_did_not_run(self):
        async def spoiled(e, case, attempt):
            return results.finalize({"id": case["id"], "error": "429 quota", "attempt": attempt})
        todo = [({"id": str(i)}, 1) for i in range(9)]
        with tempfile.TemporaryDirectory() as d:
            store = results.Store(d)
            not_run = asyncio.run(live.run_all(env(FakeServer()), todo, store, d, "t", run=spoiled, say=lambda s: None))
            self.assertEqual((live.BREAKER, 9 - live.BREAKER), (len(store.all()), len(not_run)))
            self.assertTrue(os.path.isfile(os.path.join(d, "summary.md")))

    def test_the_phone_is_never_driven_outside_eval_mode(self):
        class Off:
            def snapshot(self):
                return False, []
        sent = []
        guard = live.EvalOnly(Off(), lambda n, a: sent.append(n))
        self.assertEqual("failed", guard("sms_send", {})[0]["status"])
        self.assertEqual([], sent)
        e = env(FakeServer())
        e.client = object()
        with self.assertRaises(RuntimeError):
            live.make_driver(e, {"id": "a", "turns": ["x"]})


class Driver(unittest.TestCase):
    def test_resumption_handle_and_setup(self):
        d = session.CaseDriver({}, executors.FixtureExecutor({}, {}))
        d.start_turn("x")
        d.on_server({"sessionResumptionUpdate": {"newHandle": "abc", "resumable": True}})
        self.assertEqual("abc", d.handle)
        self.assertEqual({"handle": "abc"}, session.setup_message(CONFIG, handle=d.handle)["setup"]["sessionResumption"])


if __name__ == "__main__":
    unittest.main()
