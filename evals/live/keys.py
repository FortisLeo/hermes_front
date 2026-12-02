"""The Gemini API key for live evals: GEMINI_API_KEY from the environment, else read from the phone's app settings.

The key only ever lives in this process's memory. It is never printed, logged or written; redact() masks it in any text
that could leave the process (exception messages can contain request URLs or headers).
"""
import os
import subprocess

SETTINGS = "/data/data/com.rishitgoklani.hermes_front_mobile/files/datastore/live_settings.preferences_pb"


def _varint(b, i):
    r = s = 0
    while True:
        c = b[i]
        i += 1
        r |= (c & 0x7F) << s
        s += 7
        if c < 0x80:
            return r, i


def preference_strings(blob):
    """The string values of a Jetpack DataStore preferences file (protobuf PreferenceMap), by key."""
    out, i = {}, 0
    while i < len(blob):
        tag, i = _varint(blob, i)
        ln, i = _varint(blob, i)
        entry, i = blob[i:i + ln], i + ln
        if tag >> 3 != 1:
            continue
        j, key, val = 0, None, None
        while j < len(entry):
            t, j = _varint(entry, j)
            if t & 7 == 2:
                n, j = _varint(entry, j)
                chunk, j = entry[j:j + n], j + n
                if t >> 3 == 1:
                    key = chunk.decode("utf-8", "replace")
                elif t >> 3 == 2:
                    val = chunk
            elif t & 7 == 0:
                _, j = _varint(entry, j)
            else:
                break
        if key is None or val is None:
            continue
        k, (t2, k2) = 0, (None, None)
        t2, k = _varint(val, 0)
        if t2 & 7 == 2 and t2 >> 3 == 5:          # Value.string
            n, k = _varint(val, k)
            out[key] = val[k:k + n].decode("utf-8", "replace")
    return out


def gemini_key(runner=None):
    env = os.environ.get("GEMINI_API_KEY", "").strip()
    if env:
        return env
    run = runner or (lambda: subprocess.run(["adb", "exec-out", "su -c 'cat %s'" % SETTINGS], capture_output=True, timeout=20))
    p = run()
    key = preference_strings(p.stdout or b"").get("api_key", "").strip() if p.returncode == 0 else ""
    if not key:
        raise RuntimeError("no Gemini key: set GEMINI_API_KEY or connect the phone (adb root) with Gemini Live set up in the app")
    return key


def redact(text, key):
    return text.replace(key, "***") if key else text
