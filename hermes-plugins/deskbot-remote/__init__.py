"""Hermes plugin: registers the phone's tools as deskbot_* tools, talking to the Deskbot relay on 127.0.0.1.

Environment (optional): DESKBOT_BRIDGE_PORT (default 8643), DESKBOT_TOKEN_FILE (default ~/.hermes/deskbot-bridge-token).
Standard library only. The token is read from its file for every call and never logged or returned.
"""
import base64
import json
import logging
import os
import socket
import tempfile

log = logging.getLogger("deskbot-remote")

HOST = "127.0.0.1"  # the relay's Hermes side only ever listens on loopback
CALL_TIMEOUT = 640
LIST_TIMEOUT = 20
MAX_REPLY = 8 * 1024 * 1024


class BridgeError(RuntimeError):
    pass


class Bridge:
    """One request per connection: a JSON line out, a JSON line back."""

    def __init__(self, port=None, token_file=None, image_dir=None):
        self.port = int(port or os.environ.get("DESKBOT_BRIDGE_PORT", 8643))
        self.token_file = os.path.expanduser(token_file or os.environ.get("DESKBOT_TOKEN_FILE", "~/.hermes/deskbot-bridge-token"))
        self.image_dir = image_dir

    def _token(self):
        try:
            with open(self.token_file, encoding="utf-8") as f:
                return f.read().strip()
        except OSError:
            raise BridgeError("The Deskbot token file is missing; run `deskbot_relay.py token`.") from None

    def request(self, payload, timeout):
        payload = dict(payload, token=self._token())
        try:
            with socket.create_connection((HOST, self.port), timeout=timeout) as s:
                s.sendall((json.dumps(payload) + "\n").encode())
                chunks, size = [], 0
                while True:
                    chunk = s.recv(65536)
                    if not chunk:
                        break
                    chunks.append(chunk)
                    size += len(chunk)
                    if size > MAX_REPLY:
                        raise BridgeError("The phone's reply was too large.")
                    if chunk.endswith(b"\n"):
                        break
        except OSError as e:
            raise BridgeError("The Deskbot relay is not reachable (%s). Is `deskbot_relay.py serve` running?" % type(e).__name__) from None
        try:
            return json.loads(b"".join(chunks).decode())
        except ValueError:
            raise BridgeError("The relay answered with something that is not JSON.") from None

    def list_tools(self):
        reply = self.request({"method": "list"}, LIST_TIMEOUT)
        if not isinstance(reply.get("tools"), list):
            raise BridgeError(reply.get("message") or "The phone did not list its tools.")
        return reply["tools"]

    def call(self, name, args):
        return self._keep_images_out_of_context(name, self.request({"method": "call", "name": name, "arguments": args}, CALL_TIMEOUT))

    def _keep_images_out_of_context(self, name, reply):
        """A photo as base64 would fill the model's context: save it and hand back the path."""
        data = reply.get("data")
        if not isinstance(data, dict) or not isinstance(data.get("image_base64"), str):
            return reply
        try:
            directory = self.image_dir or os.path.join(tempfile.gettempdir(), "deskbot-images-%d" % os.getuid())
            os.makedirs(directory, mode=0o700, exist_ok=True)
            fd, path = tempfile.mkstemp(prefix="%s-" % "".join(c for c in name if c.isalnum() or c == "_"), suffix=".jpg", dir=directory)
            with os.fdopen(fd, "wb") as f:
                f.write(base64.b64decode(data["image_base64"]))
        except (OSError, ValueError):
            return reply
        kept = {k: v for k, v in data.items() if k != "image_base64"}
        kept["image_path"] = path
        return dict(reply, data=kept)


def _handler(bridge, name):
    def handle(args, **_kwargs):
        try:
            return json.dumps(bridge.call(name, args or {}))
        except BridgeError as e:
            return json.dumps({"status": "failed", "message": str(e)})
    return handle


def register(ctx, bridge=None):
    bridge = bridge or Bridge()
    try:
        tools = bridge.list_tools()
    except BridgeError as e:
        log.warning("Deskbot tools were not registered: %s Start the relay and the phone app, then restart the Hermes gateway.", e)
        return
    for tool in tools:
        name = "deskbot_" + tool["name"]
        ctx.register_tool(
            name=name,
            toolset="deskbot",
            schema={"name": name, "description": tool.get("description", ""), "parameters": tool.get("inputSchema") or {"type": "object", "properties": {}}},
            handler=_handler(bridge, tool["name"]),
        )
    log.info("registered %d Deskbot tools", len(tools))
