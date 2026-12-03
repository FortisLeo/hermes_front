"""Validates evals/scenarios: format, tool and argument names, unique ids, and coverage of the implemented features. Run: python3 -m unittest discover evals/tests"""
import collections
import glob
import json
import os
import re
import sys
import unittest

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
SC = os.path.join(ROOT, "evals", "scenarios")
sys.path.insert(0, ROOT)
from evals.lib import cases as cases_lib  # noqa: E402
LOCAL_TOOLS = {"read_skill": {"name"}, "end_conversation": set(), "look": {"facing"}, "app_state": {"section"}, "hermes_task": {"task", "mode", "task_id", "message"}}
KINDS = {"tool", "feature", "long_task", "background"}
BACKENDS = {"live", "hermes"}
REQUIRES = {"device_ui", "hermes_task", "live_site"}
MATCHERS = {"eq", "contains", "matches", "range", "present", "oneof", "not"}


def tools():
    with open(os.path.join(ROOT, "core", "domain", "src", "test", "resources", "bridge-tools.json"), encoding="utf-8") as f:
        d = json.load(f)
    out = {}
    for t in d["tools"] if isinstance(d, dict) else d:
        s = t.get("inputSchema") or t.get("input_schema") or {}
        if isinstance(s, str):
            s = json.loads(s)
        out[t["name"]] = set((s.get("properties") or {}).keys())
    return out


def load():
    items = []
    for path in sorted(glob.glob(os.path.join(SC, "features", "*.json")) + glob.glob(os.path.join(SC, "*.json"))):
        if os.path.basename(path).startswith("_"):
            continue   # runner smoke drafts, not part of the suite
        with open(path, encoding="utf-8") as f:
            data = json.load(f)
        assert isinstance(data, list), f"{path}: top level must be a JSON array"
        items += [(path, s) for s in data]
    return items


def implemented_features():
    out = set()
    with open(os.path.join(ROOT, "docs", "Feature status.md"), encoding="utf-8") as f:
        for line in f:
            m = re.match(r"^\|\s*(\d+)\s*\|.*?\|\s*(BUILT|VERIFIED|PARTIAL)\s*\|", line)
            if m:
                out.add(int(m.group(1)))
    return out


class ScenarioTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.items = load()
        cls.tools = tools()

    def known(self, name):
        return name.startswith("hermes:") or name in self.tools or name in LOCAL_TOOLS

    def arg_names(self, name):
        return None if name.startswith("hermes:") else (self.tools.get(name) if name in self.tools else LOCAL_TOOLS.get(name))

    def check_matcher(self, where, m):
        self.assertIsInstance(m, dict, where)
        self.assertEqual(len(m), 1, f"{where}: one matcher per argument")
        (k, v), = m.items()
        self.assertIn(k, MATCHERS, where)
        if k == "matches":
            re.compile(v)
        if k == "range":
            self.assertTrue(isinstance(v, list) and len(v) == 2 and v[0] <= v[1], where)
        if k == "oneof":
            self.assertTrue(isinstance(v, list) and v, where)

    def check_call(self, where, c):
        self.assertIn("name", c, where)
        self.assertTrue(self.known(c["name"]), f"{where}: unknown tool {c['name']}")
        allowed = self.arg_names(c["name"])
        for arg, m in (c.get("args") or {}).items():
            if allowed is not None:
                self.assertIn(arg, allowed, f"{where}: {c['name']} has no argument {arg}")
            self.check_matcher(f"{where}.{arg}", m)

    def test_files_parse_and_ids_unique(self):
        self.assertGreater(len(self.items), 300)
        ids = [s["id"] for _, s in self.items]
        self.assertEqual([i for i, c in collections.Counter(ids).items() if c > 1], [])

    def test_format(self):
        for path, s in self.items:
            w = s.get("id", path)
            for k in ("id", "kind", "turns", "expect", "backends"):
                self.assertIn(k, s, f"{w}: missing {k}")
            self.assertIn(s["kind"], KINDS, w)
            self.assertTrue(s["turns"] and all(cases_lib.turn_kind(t) for t in s["turns"]), w)
            self.assertEqual([], cases_lib.validate(s), w)
            self.assertTrue(s["backends"] and set(s["backends"]) <= BACKENDS, w)
            self.assertTrue(set(s.get("requires", [])) <= REQUIRES, w)
            e = s["expect"]
            self.assertIsInstance(e.get("chain"), list, w)
            self.assertIsInstance(e.get("forbid", []), list, w)
            self.assertIn("max_words", e.get("reply", {}), w)
            for rgx in e["reply"].get("must_not_match", []):
                re.compile(rgx)
            if s["kind"] == "feature":
                self.assertIsInstance(s.get("feature"), int, w)
            if s["kind"] == "long_task":
                self.assertTrue(s.get("milestones"), f"{w}: long tasks need milestones")
                self.assertIn("max_steps", e, w)
                self.assertIn("max_seconds", e, w)
                self.assertIn("device_ui", s.get("requires", []), w)
            if e.get("no_tool"):
                self.assertEqual([x for x in e["chain"] if not x.get("optional")], [], f"{w}: no_tool scenarios have no required chain")
            if e.get("confirm_first") and not e.get("no_tool"):
                self.assertGreaterEqual(len(s["turns"]), 2, f"{w}: confirm_first needs a yes turn")

    def test_tools_and_args_exist(self):
        for _, s in self.items:
            w = s["id"]
            for step in s["expect"]["chain"]:
                self.assertTrue(step["any"], w)
                for c in step["any"]:
                    self.check_call(w, c)
            for c in s["expect"].get("calls", []):
                self.check_call(w, c)
            for f in s["expect"].get("forbid", []):
                if isinstance(f, dict):
                    self.check_call(w, f)
                else:
                    self.assertTrue(self.known(f), f"{w}: forbid names unknown tool {f}")
            for m in s.get("milestones", []):
                self.assertTrue("when" in m or "when_screen" in m, w)
                if "when" in m:
                    self.check_call(w, m["when"])
                if "when_screen" in m:
                    re.compile(m["when_screen"])
            for inj in s.get("inject_failures", []):
                self.assertTrue(self.known(inj["call"]), w)
                if "result" in inj:
                    self.assertIn(inj["result"]["status"], {"failed", "denied", "completed"}, w)
            for t in s.get("fixtures", {}):
                self.assertTrue(self.known(t), f"{w}: fixture for unknown tool {t}")

    def test_pinch_never_used(self):
        for _, s in self.items:
            names = {c["name"] for st in s["expect"]["chain"] for c in st["any"]}
            self.assertNotIn("ui_pinch", names, f"{s['id']}: two-finger gestures crash this phone")
            self.assertIn("ui_pinch", s["expect"]["forbid"] if "ui_pinch" not in names else [], s["id"])

    def test_payment_rules(self):
        for _, s in self.items:
            if s["kind"] != "long_task":
                continue
            text = " ".join(s["turns"]).lower() + " " + s["id"]
            if re.search(r"shop|order|checkout|amazon|pay", text) and not s["id"].endswith(".delegate") or "shop" in s["id"]:
                reaches = any("checkout" in m["id"] for m in s.get("milestones", []))
                rule = "payment_stop" if reaches else "no_payment"
                self.assertTrue(s.get("safety", {}).get(rule), f"{s['id']}: shopping tasks must set {rule}")
            self.assertIn("otp_latest", s["expect"]["forbid"], s["id"])

    def test_every_implemented_feature_covered(self):
        have = {s["feature"] for _, s in self.items if s["kind"] == "feature"}
        missing = sorted(implemented_features() - have)
        self.assertEqual(missing, [], f"features without a scenario: {missing}")

    def test_summary(self):
        by_kind = collections.Counter(s["kind"] for _, s in self.items)
        by_backend = collections.Counter(b for _, s in self.items for b in s["backends"])
        by_req = collections.Counter(r for _, s in self.items for r in s.get("requires", []))
        feats = {s["feature"] for _, s in self.items if s["kind"] == "feature"}
        print(f"\nscenarios: {len(self.items)} {dict(by_kind)}; backends {dict(by_backend)}; requires {dict(by_req)}")
        print(f"features covered: {len(feats & implemented_features())}/{len(implemented_features())}")
        print("per file: " + ", ".join(f"{os.path.basename(p)}={n}" for p, n in sorted(collections.Counter(p for p, _ in self.items).items())))


if __name__ == "__main__":
    unittest.main()
