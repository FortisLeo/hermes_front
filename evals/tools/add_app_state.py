"""One-off helper: appends app_state to the bridge tool snapshot (it is registered in the app after the catalog is built)."""
import json
import sys

path = sys.argv[1]
d = json.load(open(path))
if not any(t["name"] == "app_state" for t in d["tools"]):
    d["tools"].append({
        "name": "app_state",
        "description": "Read the live state of the whole app: face (eyes or 3D avatar, mood, installed avatars), voice, safety, screen, persona, live settings, overlays. Call it when unsure what is on screen or what mode you are in; pass section to read just one.",
        "inputSchema": {"type": "object", "properties": {"section": {"type": "string", "description": "optional: one of face, voice, safety, screen, persona, live_settings"}}},
    })
    with open(path, "w") as f:
        json.dump(d, f, indent=0, sort_keys=True, ensure_ascii=False)
        f.write("\n")
print(len(d["tools"]))
