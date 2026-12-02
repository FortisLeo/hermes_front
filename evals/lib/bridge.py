"""Tool calls against the real phone, through the app's tool bridge (newline-delimited JSON on 127.0.0.1:8643).

The bridge port is reached with `adb forward`; the token is read at runtime from Termux (~/.hermes/deskbot-bridge-token)
with adb root. The token lives only in this process's memory: it is never printed, logged or written anywhere, and any
text that leaves this module passes through redact().
"""
import itertools
import json
import socket
import subprocess

from .executors import LIVE_RESULT_CAP, coerce_json_strings, shape_result

DEVICE_PORT = 8643
TOKEN_PATH = "/data/data/com.termux/files/home/.hermes/deskbot-bridge-token"


def _adb(args, runner=None, timeout=20):
    run = runner or (lambda a: subprocess.run(["adb"] + a, capture_output=True, text=True, timeout=timeout))
    return run(args)


def read_token(runner=None):
    """The bridge token from the phone, or raises RuntimeError without ever showing the token."""
    p = _adb(["shell", "su -c 'cat %s'" % TOKEN_PATH], runner)
    token = (p.stdout or "").strip()
    if p.returncode != 0 or not token or " " in token or "\n" in token:
        raise RuntimeError("could not read the bridge token from the phone (adb root and the Termux token file are needed)")
    return token


def forward(local_port, runner=None):
    p = _adb(["forward", "tcp:%d" % local_port, "tcp:%d" % DEVICE_PORT], runner)
    if p.returncode != 0:
        raise RuntimeError("adb forward failed: %s" % (p.stderr or "").strip()[:200])


class BridgeClient:
    """One request per connection: send a JSON line, read the JSON line that answers it."""

    def __init__(self, token, host="127.0.0.1", port=18643, timeout=90):
        self._token = token
        self.host, self.port, self.timeout = host, port, timeout
        self._ids = itertools.count(1)

    def redact(self, text):
        return text.replace(self._token, "***") if self._token else text

    def request(self, payload):
        payload = dict(payload, token=self._token)
        try:
            with socket.create_connection((self.host, self.port), timeout=self.timeout) as s:
                s.sendall((json.dumps(payload, ensure_ascii=False) + "\n").encode("utf-8"))
                buf = b""
                while not buf.endswith(b"\n"):
                    chunk = s.recv(65536)
                    if not chunk:
                        break
                    buf += chunk
        except OSError as e:
            raise RuntimeError(self.redact("bridge unreachable: %s" % e))
        try:
            return json.loads(buf.decode("utf-8"))
        except ValueError:
            raise RuntimeError(self.redact("bad bridge reply: %r" % buf[:200]))

    def list_tools(self):
        return self.request({"method": "list"}).get("tools", [])

    def call(self, name, args):
        return self.request({"method": "call", "name": name, "arguments": args or {}, "id": str(next(self._ids))})


class BridgeExecutor:
    """Runs each call on the phone, with the app's argument coercion and result shaping. Local tools stay local:
    read_skill reads the bundled guides, end_conversation just succeeds, and look is answered by [look] (which can send
    a camera frame to the session)."""

    def __init__(self, client, json_params=None, skills=None, look=None):
        self.client = client
        self.json_params = json_params or {}
        self.skills = skills
        self.look = look

    def __call__(self, name, args):
        if name == "read_skill" and self.skills is not None:
            from .executors import SKILL_RESULT_CAP
            return shape_result(self.skills(args), SKILL_RESULT_CAP), False
        if name == "end_conversation":
            return {"status": "completed", "message": "ok"}, False
        if name == "look" and self.look is not None:
            return self.look(args), False
        try:
            raw = self.client.call(name, coerce_json_strings(args, self.json_params.get(name)))
        except RuntimeError as e:
            raw = {"status": "failed", "message": str(e)}
        return shape_result(raw, LIVE_RESULT_CAP), False
