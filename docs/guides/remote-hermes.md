# A stock phone with Hermes on your computer or server

This guide connects a **non-rooted** Android phone to a Hermes Agent running somewhere else. Gemini Live alone needs none of it: add a key in Settings and skip to [step 3](#3-allow-what-the-bot-may-do).

## How it works

```
phone ── HTTPS ───────────────► Hermes API server   (chat, voice turns, hermes_task)
phone ── WSS, dialled OUT ────► Deskbot relay ◄──── 127.0.0.1:8643 ◄── deskbot-remote plugin ◄── Hermes
```

The phone sits behind your router or mobile carrier, so nothing can connect *to* it. It dials out to a small relay next to Hermes. The relay offers Hermes, on loopback only, the same newline-delimited JSON protocol the app serves locally on a rooted phone, so the tools appear as `deskbot_*`. The phone still checks the token on every request and applies its own kill switch, deny lists, confirmations and audit.

## 1. What you need

| Item | Notes |
| --- | --- |
| An Android phone (Android 11+ recommended; screenshots need 11, several media and haptic tools need 12) | No root, no adb grants. |
| A computer or server running Hermes Agent | With its OpenAI-compatible API server enabled and an `API_SERVER_KEY`. |
| Python 3.10+ on that machine | For the relay (one dependency: `websockets`, BSD-3-Clause). |
| A private way to reach that machine with TLS | Tailscale (easiest) or your own domain with a reverse proxy. |

## 2. Install the app

Build (`./gradlew assembleDebug`) and copy `app/build/outputs/apk/debug/app-debug.apk` to the phone, or `adb install` it. Do not run `scripts/grant_all.sh`: it needs root.

## 3. Allow what the bot may do

The introduction, and **Phone setup** in the hidden menu, list every permission with its live status and an **Allow** button. Android 13+ greys out Accessibility and Notification access for apps installed outside a store: use **Open app info**, then the menu in the corner, **Allow restricted settings**, and try again.

| Turn on | For |
| --- | --- |
| Accessibility service | `ui_*`, `screen_state`, `screenshot`, and the volume-down x3 emergency stop. Without it, use the spoken "emergency stop". |
| Notification access | Notification tools and `now_playing`. |
| Display over other apps | Floating avatar, overlays, and opening apps or settings pages while Deskbot is in the background. |
| Unrestricted battery use | Keeping the relay connection and wake word alive. Some makers also need "autostart" enabled. |
| Microphone, notifications | Voice and the running-service notification. |
| Local network (Android 17+) | Only if Hermes or other devices are on your own network. |
| The rest | Only for the tools you want (contacts, calendar, messages, location, files, usage access, system settings, Do Not Disturb). |

### What differs without root

| Tool | Without root |
| --- | --- |
| `shell` | Not offered to any model; a call answers "That needs a rooted phone". |
| `radio` | Reads the radios; to switch one it opens the settings page for you. |
| `settings_put` | System table only, with Modify system settings allowed. |
| `system_report`, `package_info` | Public Android readings; no CPU list or standby bucket. |
| `device_logs` | Only the app's own log lines. |
| `ui_drag` | A slow accessibility swipe. |
| `avatar_import`, `avatar_import_clip` | Only files the app may read (use All files access). |

All other tools work the same, subject to the permissions above. Without All files access, notes, scans and logs go to the app's own external folder instead of `/sdcard/Deskbot` (decided when the app starts).

## 4. Set up the Hermes machine

Run these on that machine, from a copy of this repository.

1. **API server.** In `~/.hermes/.env` set `API_SERVER_ENABLED=true` and a long random `API_SERVER_KEY`. Leave it listening on `127.0.0.1:8642`; step 5 publishes it with TLS.
2. **Relay.**
   ```sh
   python3 -m venv ~/.deskbot-relay && ~/.deskbot-relay/bin/pip install -r hermes-plugins/requirements.txt
   ~/.deskbot-relay/bin/python hermes-plugins/deskbot_relay.py token     # creates ~/.hermes/deskbot-bridge-token (owner-only), prints nothing secret
   ~/.deskbot-relay/bin/python hermes-plugins/deskbot_relay.py serve     # phones on 127.0.0.1:8644, Hermes on 127.0.0.1:8643
   ```
3. **Plugin and skills.**
   ```sh
   cp -r hermes-plugins/deskbot-remote ~/.hermes/plugins/
   hermes plugins enable deskbot-remote
   cp -r hermes-skills/deskbot ~/.hermes/skills/
   ```
   If you already use the `deskbot-phone` plugin on this machine, keep one of the two enabled.

To keep the relay running, a systemd user unit (`~/.config/systemd/user/deskbot-relay.service`) is enough; adjust the path to the repository:

```ini
[Service]
ExecStart=%h/.deskbot-relay/bin/python %h/deskbot/hermes-plugins/deskbot_relay.py serve
Restart=always
[Install]
WantedBy=default.target
```

## 5. Publish it privately, with TLS

The app refuses unencrypted connections to anything but itself. Pick one.

### A. Tailscale (recommended)

Install Tailscale on the machine and the phone, enable HTTPS certificates for the tailnet, then:

```sh
tailscale serve --bg --https=443  http://127.0.0.1:8642    # Hermes API
tailscale serve --bg --https=8443 http://127.0.0.1:8644    # relay (WebSocket)
tailscale serve status
```

Hermes URL: `https://<machine>.<tailnet>.ts.net`. Relay URL: `wss://<machine>.<tailnet>.ts.net:8443`. Use `serve`, **not** `funnel`: funnel would put both on the public internet.

### B. Your own domain and a reverse proxy

With Caddy (certificates are automatic):

```
hermes.example.com {
    reverse_proxy 127.0.0.1:8642
}
relay.example.com {
    reverse_proxy 127.0.0.1:8644
}
```

This is reachable from the internet. The API key and the bridge token are then all that protect your agent and your phone: keep both long and random, and prefer a firewall rule or VPN that limits who can connect. Never publish port 8643.

### C. The relay's own TLS

`serve --listen 0.0.0.0:8644 --tls-cert cert.pem --tls-key key.pem`. The certificate must be one Android already trusts (for example from `tailscale cert` or Let's Encrypt); self-signed certificates are rejected.

### D. Unencrypted on a private network (last resort)

Only if the network or VPN itself encrypts. Listen on the private address (`serve --listen 100.x.y.z:8644 --allow-private-cleartext`, and set Hermes' API server to that address), use `http://100.x.y.z:8642` and `ws://100.x.y.z:8644`, and switch on **Allow unencrypted private network** in the app. Only literal private IP addresses are accepted, never names. Anyone on that network can read your key and token.

## 6. Pair the phone

Print a pairing string on the Hermes machine:

```sh
set -a; . ~/.hermes/.env; set +a
~/.deskbot-relay/bin/python hermes-plugins/deskbot_relay.py pair \
  --relay-url wss://<relay address> --hermes-url https://<hermes address> --api-key-env API_SERVER_KEY
```

The string **contains the API key and the token**. Move it to the phone through something private (a password manager, not a chat), then clear it. In the app open **Connect Hermes**, paste it, press **Fill in from pairing string**, then **Test connection** and **Save**. You can also type the four fields by hand.

Finally restart the Hermes gateway **while the app is connected**: plugin tools are registered only at gateway start.

## 7. Reading the connection test

| Line | If it fails |
| --- | --- |
| Phone to Hermes | "Nothing accepted the connection": the API server or the proxy is not running. "Rejected the API key": copy `API_SERVER_KEY` again. "Certificate is not trusted": see 5C. "Name could not be found" or "did not answer in time": the phone is not on the tailnet or network. |
| Hermes to phone | "Relay rejected the bridge token": the app and the relay's token file differ; pair again. "HTTP 4xx/5xx": the relay address points at something else, or the proxy cannot reach the relay. |
| Live link | The one-off test worked but the lasting connection is not up: switch **Let Hermes use this phone** on and save. |
| Hermes tools | Hermes has not asked for the tools: enable `deskbot-remote` and restart the gateway. |

The app reconnects by itself, waiting 1 s, then doubling up to 60 s. The current state is shown on the Connect Hermes page and in `app_state` (section `phone`).

## 8. Security

- The bridge token is **full control of the offered phone tools**. To rotate it, delete `~/.hermes/deskbot-bridge-token`, run `token` again, restart the relay and pair again.
- Both ends prove they know the token (HMAC-SHA-256 challenge and response) before any request is accepted; the token is not sent during sign-in. Requests that follow carry it, inside TLS, and the phone checks it on every one.
- The relay's Hermes side binds to `127.0.0.1` only. Other users of that machine who can read the token file can use the phone.
- The kill switch (spoken "emergency stop", volume down three times, or the Debug screen) refuses every remote call until reset on the phone. To cut the link, switch **Let Hermes use this phone** off.
- Connects and disconnects go to the audit log; every remote call shows under Debug.
- The key, token and relay address are kept in the app's DataStore, which is excluded from cloud backup and device transfer.
- Photos and screenshots Hermes asks for are saved by the plugin to a private temporary folder on the Hermes machine.

## 9. Run the relay tests

```sh
~/.deskbot-relay/bin/python -m unittest discover -s hermes-plugins/tests
```

## Verifying on a real phone

None of the non-root behaviour has been verified on a device yet. After installing on a stock phone, check:

1. First launch shows no root prompt and no crash; Phone setup says "not rooted".
2. Each **Allow** button opens the right page, and its status flips after granting.
3. With accessibility on: `ui_tree` and `screenshot` work, and volume down x3 trips the kill switch.
4. Gemini Live converses with no Hermes configured; asking for a long task says Hermes is not set up.
5. Pair, **Test connection** passes, Hermes lists `deskbot_*` tools without `deskbot_shell`, and a call such as `deskbot_battery` works on Wi-Fi and on mobile data.
6. Turn networking off and on, and restart the relay: the link comes back. Screen off for 30 minutes: it is still connected.
7. Option 5D, if you use it: the `http://` address works only with the switch on.
8. Reboot the phone: the link returns; wake listening asks for a tap if Android refused the microphone.
