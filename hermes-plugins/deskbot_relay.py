#!/usr/bin/env python3
"""Deskbot relay: lets a Hermes on this machine use a phone that is behind NAT.

The phone connects OUT to this relay over a WebSocket; Hermes talks to the relay on 127.0.0.1 with exactly the protocol the phone serves
locally (newline-delimited JSON, token). The relay only forwards: the phone still checks the token, its kill switch, deny lists and audit.

    python3 deskbot_relay.py token                      # create the shared token (once)
    python3 deskbot_relay.py serve                      # phone side on 127.0.0.1:8644 (put TLS in front), Hermes side on 127.0.0.1:8643
    python3 deskbot_relay.py pair --relay-url wss://... # print the pairing string for the app

Needs the `websockets` package (BSD-3-Clause), see requirements.txt. Nothing here logs the token, proofs or messages.
"""
import argparse
import asyncio
import base64
import hashlib
import hmac
import ipaddress
import itertools
import json
import logging
import os
import secrets
import ssl
import sys
import time

PROTOCOL_VERSION = 1
DOMAIN = "deskbot-relay-v1"
MIN_TOKEN = 24
UNAUTHORIZED = 4401
REPLACED = 4000
MAX_LOCAL_LINE = 256 * 1024          # same limit as the phone's own bridge
MAX_PHONE_FRAME = 8 * 1024 * 1024    # replies carry photos and screenshots
CALL_TIMEOUT = 630                   # the longest tool (a ten minute recording) plus slack
DEFAULT_TOKEN_FILE = "~/.hermes/deskbot-bridge-token"

log = logging.getLogger("deskbot-relay")


def proof(token, *parts):
    return hmac.new(token.encode(), "|".join((DOMAIN,) + parts).encode(), hashlib.sha256).hexdigest()


def phone_proof(token, relay_nonce, phone_nonce, role):
    return proof(token, "phone", relay_nonce, phone_nonce, role)


def relay_proof(token, relay_nonce, phone_nonce):
    return proof(token, "relay", phone_nonce, relay_nonce)


def pairing_string(relay_url="", hermes_url="", api_key="", token=""):
    """One paste for the app. It contains secrets: treat it like a password."""
    fields = {k: v for k, v in (("relay", relay_url), ("hermes", hermes_url), ("key", api_key), ("token", token)) if v}
    body = json.dumps(fields, separators=(",", ":"), sort_keys=True).encode()
    return "deskbot1:" + base64.urlsafe_b64encode(body).decode().rstrip("=")


def host_scope(host):
    """'loopback', 'private' or 'other', from the text alone (names are never resolved)."""
    if host == "localhost":
        return "loopback"
    try:
        ip = ipaddress.ip_address(host)
    except ValueError:
        return "other"
    if ip.is_loopback:
        return "loopback"
    private = ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "100.64.0.0/10", "fc00::/7", "fe80::/10")
    return "private" if any(ip in ipaddress.ip_network(n) for n in private if ipaddress.ip_network(n).version == ip.version) else "other"


def listen_problem(host, tls, allow_private_cleartext):
    """Why the phone side may not listen like this, or None."""
    if tls or host_scope(host) == "loopback":
        return None
    if allow_private_cleartext and host_scope(host) == "private":
        return None
    return ("refusing to listen on %s without TLS. Listen on 127.0.0.1 behind a TLS reverse proxy or `tailscale serve`, "
            "or give --tls-cert and --tls-key (for a private address only, --allow-private-cleartext)." % host)


def read_token(path):
    with open(os.path.expanduser(path), encoding="utf-8") as f:
        token = f.read().strip()
    if len(token) < MIN_TOKEN:
        raise ValueError("the token in %s is shorter than %d characters; create a new one" % (path, MIN_TOKEN))
    return token


def create_token(path):
    """Creates the token file (owner-only) unless it exists. Returns True when created."""
    path = os.path.expanduser(path)
    if os.path.exists(path):
        return False
    os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        f.write(secrets.token_urlsafe(32) + "\n")
    return True


def _failed(message, status="failed"):
    return {"status": status, "message": message}


class Relay:
    def __init__(self, token, call_timeout=CALL_TIMEOUT, handshake_timeout=10, auth_fail_delay=1.0, max_pending_auth=16):
        if len(token) < MIN_TOKEN:
            raise ValueError("token too short")
        self._token = token
        self.call_timeout = call_timeout
        self.handshake_timeout = handshake_timeout
        self.auth_fail_delay = auth_fail_delay
        self._max_pending_auth = max_pending_auth
        self._pending_auth = 0
        self._phone = None
        self._waiting = {}               # id -> (connection, future)
        self._ids = itertools.count(1)
        self.hermes_seen = None          # when a local client last asked for the tool list

    @property
    def phone_connected(self):
        return self._phone is not None

    # ----- phone side -------------------------------------------------------

    async def _sign_in(self, ws):
        """The handshake; returns the role, or None when the peer does not know the token."""
        nonce = secrets.token_hex(24)
        await ws.send(json.dumps({"type": "challenge", "v": PROTOCOL_VERSION, "nonce": nonce}))
        try:
            hello = json.loads(await asyncio.wait_for(ws.recv(), self.handshake_timeout))
            role, theirs, given = hello["role"], hello["nonce"], hello["proof"]
            if hello["type"] != "auth" or role not in ("link", "probe") or not 16 <= len(theirs) <= 128:
                return None
            if not hmac.compare_digest(str(given).encode(), phone_proof(self._token, nonce, theirs, role).encode()):
                return None
        except (asyncio.TimeoutError, ValueError, KeyError, TypeError):
            return None
        await ws.send(json.dumps({"type": "ready", "proof": relay_proof(self._token, nonce, theirs)}))
        return role

    async def handle_phone(self, ws):
        if self._pending_auth >= self._max_pending_auth:
            await ws.close(1013, "busy")
            return
        self._pending_auth += 1
        try:
            role = await self._sign_in(ws)
        finally:
            self._pending_auth -= 1
        if role is None:
            log.warning("a connection failed to sign in")
            await asyncio.sleep(self.auth_fail_delay)
            await ws.close(UNAUTHORIZED, "unauthorized")
            return
        if role == "probe":
            await self._probe(ws)
            return
        previous, self._phone = self._phone, ws
        if previous is not None:
            await previous.close(REPLACED, "replaced")
        log.info("phone connected")
        try:
            async for frame in ws:
                self._resolve(ws, frame)
        finally:
            if self._phone is ws:
                self._phone = None
                log.info("phone disconnected")
            for _, (conn, future) in list(self._waiting.items()):
                if conn is ws and not future.done():
                    future.set_result(_failed("The phone disconnected before it answered."))

    def _resolve(self, ws, frame):
        try:
            message = json.loads(frame)
            conn, future = self._waiting[message["id"]]
            if message["type"] == "response" and conn is ws and not future.done():
                future.set_result(message["response"])
        except (ValueError, KeyError, TypeError):
            pass

    async def _probe(self, ws):
        """The app's connection test: try the way back to the phone (Hermes side of the relay -> phone) and say what Hermes has done."""
        try:
            if json.loads(await asyncio.wait_for(ws.recv(), self.handshake_timeout)).get("type") != "check":
                return
            rid = next(self._ids)
            await ws.send(json.dumps({"type": "request", "id": rid, "request": {"method": "list", "token": self._token}}))
            answer = json.loads(await asyncio.wait_for(ws.recv(), self.handshake_timeout))
            tools = answer.get("response", {}).get("tools") if answer.get("id") == rid else None
            seen = None if self.hermes_seen is None else int(time.monotonic() - self.hermes_seen)
            await ws.send(json.dumps({"type": "check_result", "ok": isinstance(tools, list), "tools": len(tools or []),
                                      "hermes_seen_seconds": seen, "link_connected": self.phone_connected}))
            await ws.wait_closed()
        except (asyncio.TimeoutError, ValueError, AttributeError):
            await ws.close(1002, "bad probe")

    async def ask(self, request):
        """Forwards one bridge request to the phone and returns its reply."""
        phone = self._phone
        if phone is None:
            return _failed("The phone is not connected to the relay. Open the Deskbot app and check its Connect Hermes page.")
        rid = next(self._ids)
        future = asyncio.get_running_loop().create_future()
        self._waiting[rid] = (phone, future)
        try:
            await phone.send(json.dumps({"type": "request", "id": rid, "request": request}))
            return await asyncio.wait_for(future, self.call_timeout)
        except asyncio.TimeoutError:
            return _failed("The phone did not answer in time.")
        except Exception as e:  # the socket died while sending
            return _failed("Could not reach the phone (%s)." % type(e).__name__)
        finally:
            self._waiting.pop(rid, None)

    # ----- Hermes side (loopback only) --------------------------------------

    async def handle_local(self, reader, writer):
        try:
            try:
                line = await asyncio.wait_for(reader.readline(), 10)
                request = json.loads(line)
                if not isinstance(request, dict):
                    raise ValueError
            except (asyncio.TimeoutError, ValueError):
                reply = _failed("Invalid JSON", "bad_request")
            else:
                given = request.get("token")
                if not isinstance(given, str) or not hmac.compare_digest(given.encode(), self._token.encode()):
                    reply = _failed("Unauthorized", "denied")
                else:
                    if request.get("method") == "list":
                        self.hermes_seen = time.monotonic()
                    reply = await self.ask(request)
            writer.write((json.dumps(reply) + "\n").encode())
            await writer.drain()
        except (ConnectionError, ValueError):
            pass
        finally:
            writer.close()


async def serve(relay, host, port, local_port, ssl_context=None):
    """Starts both listeners; returns (phone_server, local_server)."""
    from websockets.asyncio.server import serve as websocket_serve

    phone = await websocket_serve(relay.handle_phone, host, port, ssl=ssl_context, max_size=MAX_PHONE_FRAME, ping_interval=20, ping_timeout=20)
    local = await asyncio.start_server(relay.handle_local, "127.0.0.1", local_port, limit=MAX_LOCAL_LINE)
    return phone, local


def _parse_listen(value):
    host, _, port = value.rpartition(":")
    if not host or not port.isdigit():
        raise argparse.ArgumentTypeError("use HOST:PORT")
    return host.strip("[]"), int(port)


def _api_key(args):
    if args.api_key_file:
        with open(os.path.expanduser(args.api_key_file), encoding="utf-8") as f:
            return f.read().strip()
    return os.environ.get(args.api_key_env, "") if args.api_key_env else ""


def build_parser():
    parser = argparse.ArgumentParser(description="Relay between a Deskbot phone and Hermes on this machine.")
    parser.add_argument("--token-file", default=DEFAULT_TOKEN_FILE)
    sub = parser.add_subparsers(dest="command", required=True)
    s = sub.add_parser("serve")
    s.add_argument("--listen", type=_parse_listen, default=("127.0.0.1", 8644), help="where phones connect (default 127.0.0.1:8644)")
    s.add_argument("--local-port", type=int, default=8643, help="the loopback port Hermes uses (default 8643)")
    s.add_argument("--tls-cert")
    s.add_argument("--tls-key")
    s.add_argument("--allow-private-cleartext", action="store_true", help="listen without TLS on a private-network address")
    sub.add_parser("token")
    p = sub.add_parser("pair")
    p.add_argument("--relay-url", required=True, help="the wss:// address the phone will use")
    p.add_argument("--hermes-url", default="", help="the https:// address of the Hermes API server, as the phone sees it")
    group = p.add_mutually_exclusive_group()
    group.add_argument("--api-key-env", help="environment variable holding the Hermes API key")
    group.add_argument("--api-key-file", help="file holding the Hermes API key")
    return parser


async def _run(args):
    host, port = args.listen
    tls = bool(args.tls_cert)
    problem = listen_problem(host, tls, args.allow_private_cleartext)
    if problem:
        raise SystemExit(problem)
    context = None
    if tls:
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.minimum_version = ssl.TLSVersion.TLSv1_2
        context.load_cert_chain(args.tls_cert, args.tls_key)
    relay = Relay(read_token(args.token_file))
    await serve(relay, host, port, args.local_port, context)
    log.info("phones connect to %s://%s:%d, Hermes uses 127.0.0.1:%d", "wss" if tls else "ws", host, port, args.local_port)
    await asyncio.Future()


def main(argv=None):
    args = build_parser().parse_args(argv)
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(name)s %(message)s")
    logging.getLogger("websockets").setLevel(logging.WARNING)
    if args.command == "token":
        created = create_token(args.token_file)
        print("created %s" % args.token_file if created else "%s already exists; left unchanged" % args.token_file)
    elif args.command == "pair":
        print("Paste this into the app (Connect Hermes). It contains your key and token: do not share it.", file=sys.stderr)
        print(pairing_string(args.relay_url, args.hermes_url, _api_key(args), read_token(args.token_file)))
    else:
        try:
            asyncio.run(_run(args))
        except KeyboardInterrupt:
            pass


if __name__ == "__main__":
    main()
