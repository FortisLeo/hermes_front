"""Relay and plugin tests. Run: python3 -m unittest discover -s hermes-plugins/tests (needs `websockets`)."""
import asyncio
import base64
import importlib.util
import io
import json
import os
import stat
import sys
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, ROOT)

import deskbot_relay as relay_mod  # noqa: E402
from websockets.asyncio.client import connect  # noqa: E402
from websockets.exceptions import ConnectionClosed  # noqa: E402

spec = importlib.util.spec_from_file_location("deskbot_remote", os.path.join(ROOT, "deskbot-remote", "__init__.py"))
plugin = importlib.util.module_from_spec(spec)
spec.loader.exec_module(plugin)

with open(os.path.join(ROOT, "fixtures", "relay-protocol.json"), encoding="utf-8") as f:
    FIXTURE = json.load(f)

TOKEN = FIXTURE["token"]
TOOLS = [{"name": "battery", "description": "Battery.", "inputSchema": {"type": "object", "properties": {}}}]


class FakePhone:
    """Signs in like the app and answers bridge requests, checking the token as the app does."""

    def __init__(self, url, token=TOKEN, role="link"):
        self.url, self.token, self.role = url, token, role
        self.requests, self.ws, self.task = [], None, None

    async def sign_in(self):
        self.ws = await connect(self.url)
        challenge = json.loads(await self.ws.recv())
        nonce = "p" * 32
        await self.ws.send(json.dumps({"type": "auth", "role": self.role, "nonce": nonce,
                                       "proof": relay_mod.phone_proof(self.token, challenge["nonce"], nonce, self.role)}))
        ready = json.loads(await self.ws.recv())
        assert ready["proof"] == relay_mod.relay_proof(self.token, challenge["nonce"], nonce)
        return self

    def reply_to(self, request):
        if request.get("token") != self.token:
            return {"status": "denied", "message": "Unauthorized"}
        if request["method"] == "list":
            return {"tools": TOOLS}
        if request["name"] == "camera_capture":
            return {"status": "completed", "message": "ok", "data": {"image_base64": base64.b64encode(b"jpeg").decode()}}
        return {"status": "completed", "message": "85 percent", "data": None}

    async def answer(self):
        try:
            async for frame in self.ws:
                m = json.loads(frame)
                self.requests.append(m["request"])
                await self.ws.send(json.dumps({"type": "response", "id": m["id"], "response": self.reply_to(m["request"])}))
        except ConnectionClosed:
            pass

    async def start(self):
        await self.sign_in()
        self.task = asyncio.create_task(self.answer())
        return self


class RelayTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.relay = relay_mod.Relay(TOKEN, call_timeout=2, handshake_timeout=1, auth_fail_delay=0)
        self.phone_server, self.local_server = await relay_mod.serve(self.relay, "127.0.0.1", 0, 0)
        self.url = "ws://127.0.0.1:%d" % self.phone_server.sockets[0].getsockname()[1]
        self.port = self.local_server.sockets[0].getsockname()[1]
        self.dir = tempfile.TemporaryDirectory()
        self.token_file = os.path.join(self.dir.name, "token")
        with open(self.token_file, "w") as f:
            f.write(TOKEN + "\n")
        self.phones = []

    async def asyncTearDown(self):
        for p in self.phones:
            if p.ws:
                await p.ws.close()
        self.phone_server.close()
        self.local_server.close()
        await self.phone_server.wait_closed()
        self.dir.cleanup()

    async def phone(self, **kw):
        p = await FakePhone(self.url, **kw).start()
        self.phones.append(p)
        await asyncio.sleep(0.05)
        return p

    async def local(self, payload):
        reader, writer = await asyncio.open_connection("127.0.0.1", self.port)
        writer.write((payload if isinstance(payload, str) else json.dumps(payload)).encode() + b"\n")
        await writer.drain()
        line = await asyncio.wait_for(reader.readline(), 5)
        writer.close()
        return json.loads(line)

    def bridge(self):
        return plugin.Bridge(port=self.port, token_file=self.token_file, image_dir=os.path.join(self.dir.name, "img"))

    async def test_forwards_list_and_call_with_the_token(self):
        phone = await self.phone()
        self.assertEqual(TOOLS, (await self.local({"method": "list", "token": TOKEN}))["tools"])
        reply = await self.local({"method": "call", "name": "battery", "arguments": {}, "token": TOKEN})
        self.assertEqual("85 percent", reply["message"])
        self.assertEqual(TOKEN, phone.requests[-1]["token"])

    async def test_local_client_without_the_token_never_reaches_the_phone(self):
        phone = await self.phone()
        for bad in ({"method": "list"}, {"method": "list", "token": "wrong"}, {"method": "list", "token": 5}):
            self.assertEqual("denied", (await self.local(bad))["status"])
        self.assertEqual("bad_request", (await self.local("not json"))["status"])
        self.assertEqual([], phone.requests)

    async def test_a_phone_with_the_wrong_token_is_closed_as_unauthorized_and_learns_nothing(self):
        ws = await connect(self.url)
        await ws.recv()
        await ws.send(json.dumps({"type": "auth", "role": "link", "nonce": "x" * 32, "proof": "0" * 64}))
        with self.assertRaises(ConnectionClosed) as closed:
            await ws.recv()
        self.assertEqual(relay_mod.UNAUTHORIZED, closed.exception.rcvd.code)
        self.assertFalse(self.relay.phone_connected)

    async def test_rubbish_or_silence_during_sign_in_is_refused(self):
        for first in ("{}", "[1]", "nonsense", None):
            ws = await connect(self.url)
            await ws.recv()
            if first is not None:
                await ws.send(first)
            with self.assertRaises(ConnectionClosed):
                await asyncio.wait_for(ws.recv(), 3)
        self.assertFalse(self.relay.phone_connected)

    async def test_says_plainly_when_no_phone_is_connected(self):
        reply = await self.local({"method": "list", "token": TOKEN})
        self.assertEqual("failed", reply["status"])
        self.assertIn("not connected", reply["message"])

    async def test_a_new_phone_connection_replaces_the_old_one(self):
        first = await self.phone()
        await self.phone()
        await asyncio.wait_for(first.task, 3)
        self.assertEqual(TOOLS, (await self.local({"method": "list", "token": TOKEN}))["tools"])

    async def test_a_phone_that_does_not_answer_times_out(self):
        silent = FakePhone(self.url)
        await silent.sign_in()
        self.phones.append(silent)
        await asyncio.sleep(0.05)
        self.assertIn("did not answer", (await self.local({"method": "list", "token": TOKEN}))["message"])

    async def test_the_probe_tries_the_way_back_without_replacing_the_live_link(self):
        link = await self.phone()
        await self.local({"method": "list", "token": TOKEN})
        probe = await FakePhone(self.url, role="probe").sign_in()
        self.phones.append(probe)
        await probe.ws.send(json.dumps({"type": "check"}))
        request = json.loads(await probe.ws.recv())
        await probe.ws.send(json.dumps({"type": "response", "id": request["id"], "response": probe.reply_to(request["request"])}))
        result = json.loads(await probe.ws.recv())
        self.assertEqual((True, 1, True), (result["ok"], result["tools"], result["link_connected"]))
        self.assertIsNotNone(result["hermes_seen_seconds"])
        self.assertTrue(self.relay.phone_connected)
        self.assertFalse(link.task.done())

    async def test_the_plugin_registers_deskbot_tools_and_calls_them(self):
        await self.phone()
        registered = {}

        class Ctx:
            def register_tool(self, name, toolset, schema, handler):
                registered[name] = (toolset, schema, handler)

        await asyncio.to_thread(plugin.register, Ctx(), self.bridge())
        self.assertEqual(["deskbot_battery"], list(registered))
        toolset, schema, handler = registered["deskbot_battery"]
        self.assertEqual("deskbot", toolset)
        self.assertEqual(TOOLS[0]["inputSchema"], schema["parameters"])
        out = await asyncio.to_thread(handler, {}, session_id="s")
        self.assertEqual("85 percent", json.loads(out)["message"])
        self.assertNotIn(TOKEN, out)

    async def test_the_plugin_saves_photos_instead_of_returning_base64(self):
        await self.phone()
        reply = await asyncio.to_thread(self.bridge().call, "camera_capture", {})
        self.assertNotIn("image_base64", reply["data"])
        with open(reply["data"]["image_path"], "rb") as f:
            self.assertEqual(b"jpeg", f.read())

    async def test_the_plugin_registers_nothing_without_a_phone_and_does_not_raise(self):
        class Ctx:
            def register_tool(self, **kw):
                raise AssertionError("nothing to register")

        with self.assertLogs("deskbot-remote", "WARNING") as logs:
            await asyncio.to_thread(plugin.register, Ctx(), self.bridge())
        self.assertNotIn(TOKEN, "".join(logs.output))

    async def test_nothing_logged_contains_the_token(self):
        with self.assertLogs("deskbot-relay", "INFO") as logs:
            await self.phone()
            await self.local({"method": "list", "token": TOKEN})
            await self.local({"method": "list", "token": "wrong-wrong-wrong-wrong-wrong"})
        self.assertNotIn(TOKEN, "".join(logs.output))


class PureTest(unittest.TestCase):
    def test_proofs_match_the_shared_fixture(self):
        f = FIXTURE
        self.assertEqual(f["phoneProofLink"], relay_mod.phone_proof(f["token"], f["relayNonce"], f["phoneNonce"], "link"))
        self.assertEqual(f["phoneProofProbe"], relay_mod.phone_proof(f["token"], f["relayNonce"], f["phoneNonce"], "probe"))
        self.assertEqual(f["relayProof"], relay_mod.relay_proof(f["token"], f["relayNonce"], f["phoneNonce"]))

    def test_pairing_string_matches_the_shared_fixture(self):
        p = FIXTURE["pairing"]
        self.assertEqual(p["encoded"], relay_mod.pairing_string(p["relay"], p["hermes"], p["key"], p["token"]))

    def test_cleartext_listening_is_only_for_loopback_or_an_explicit_private_address(self):
        ok = relay_mod.listen_problem
        self.assertIsNone(ok("127.0.0.1", False, False))
        self.assertIsNone(ok("0.0.0.0", True, False))
        self.assertIsNotNone(ok("0.0.0.0", False, False))
        self.assertIsNotNone(ok("0.0.0.0", False, True))
        self.assertIsNotNone(ok("192.168.1.5", False, False))
        self.assertIsNone(ok("192.168.1.5", False, True))
        self.assertIsNone(ok("100.101.102.103", False, True))
        self.assertIsNotNone(ok("8.8.8.8", False, True))
        self.assertIsNotNone(ok("my-host", False, True))

    def test_token_file_is_private_never_overwritten_and_not_printed(self):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "sub", "token")
            out = io.StringIO()
            with redirect_stdout(out):
                relay_mod.main(["--token-file", path, "token"])
            token = relay_mod.read_token(path)
            self.assertEqual(0o600, stat.S_IMODE(os.stat(path).st_mode))
            self.assertNotIn(token, out.getvalue())
            self.assertFalse(relay_mod.create_token(path))
            self.assertEqual(token, relay_mod.read_token(path))

    def test_pair_command_reads_the_key_from_the_environment(self):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "token")
            relay_mod.create_token(path)
            os.environ["DESKBOT_TEST_KEY"] = "k-123"
            try:
                out = io.StringIO()
                with redirect_stdout(out), redirect_stderr(io.StringIO()):
                    relay_mod.main(["--token-file", path, "pair", "--relay-url", "wss://r.example", "--api-key-env", "DESKBOT_TEST_KEY"])
            finally:
                del os.environ["DESKBOT_TEST_KEY"]
            body = out.getvalue().strip().split(":", 1)[1]
            fields = json.loads(base64.urlsafe_b64decode(body + "=" * (-len(body) % 4)))
            self.assertEqual({"relay": "wss://r.example", "key": "k-123", "token": relay_mod.read_token(path)}, fields)

    def test_short_tokens_are_refused(self):
        with self.assertRaises(ValueError):
            relay_mod.Relay("short")

    def test_plugin_reports_a_missing_relay_plainly(self):
        with tempfile.NamedTemporaryFile("w", delete=False) as f:
            f.write(TOKEN)
        try:
            reply = json.loads(plugin._handler(plugin.Bridge(port=1, token_file=f.name), "battery")({}))
        finally:
            os.unlink(f.name)
        self.assertEqual("failed", reply["status"])
        self.assertIn("not reachable", reply["message"])


if __name__ == "__main__":
    unittest.main()
