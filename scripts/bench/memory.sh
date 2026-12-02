#!/usr/bin/env bash
# Memory bench for the Deskbot app (read-only apart from launching the activity and sending HOME).
# Captures PSS / RSS / graphics / native / Java heap from `dumpsys meminfo` for:
#   foreground    the app on screen right now (the face is read from app_state: eyes or 3D avatar)
#   live          a live conversation, only with --live (you tap the wave; the script waits for Enter)
#   backgrounded  after HOME plus a settle time (--settle, default 45 s), when the trim policy should have freed caches
# and writes a markdown table between the memory-bench markers in docs/memory-pressure-test.md (re-running replaces it).
# Usage: scripts/bench/memory.sh [--live] [--settle SECONDS] [--label TEXT]
# Prints ok / FAIL per step. Never kills, installs or restarts anything: use it on the build you want to measure.
set -u
# shellcheck source=lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
LIVE=0; SETTLE=45; LABEL=$(date '+%Y-%m-%d %H:%M')
while [ $# -gt 0 ]; do
  case "$1" in --live) LIVE=1;; --settle) SETTLE=$2; shift;; --label) LABEL=$2; shift;; *) echo "FAIL unknown option $1"; exit 2;; esac
  shift
done
DOC="$ROOT/docs/memory-pressure-test.md"; START='<!-- memory-bench:start -->'; END='<!-- memory-bench:end -->'
ROWS=$(mktemp); trap 'rm -f "$ROWS"' EXIT
FAILED=0
ok() { echo "ok   $*"; }
fail() { echo "FAIL $*"; FAILED=1; }

adb get-state >/dev/null 2>&1 && ok "phone attached" || { fail "no phone attached"; exit 1; }
adb shell pm path "$PKG" >/dev/null 2>&1 && ok "$PKG installed" || { fail "$PKG not installed"; exit 1; }
VERSION=$(adb shell dumpsys package "$PKG" | grep -m1 versionName | tr -d ' \r' | cut -d= -f2)

pid() { adb shell pidof "$PKG" | tr -d '\r' | awk '{print $1}'; }

# kb <section label> -> the PSS number of that line of "App Summary" (first number after the label)
snapshot() { # state
  local state=$1 p out
  p=$(pid); [ -n "$p" ] || { fail "$state: app not running"; return 1; }
  out=$(adb shell dumpsys meminfo "$p" | tr -d '\r')
  field() { printf '%s\n' "$out" | awk -v k="$1" '$0 ~ k {for (i=1;i<=NF;i++) if ($i ~ /^[0-9]+$/) {print $i; exit}}'; }
  local java native gfx code other total rss face
  java=$(field "Java Heap:"); native=$(field "Native Heap:"); gfx=$(field "Graphics:"); code=$(field "Code:"); other=$(field "Private Other:")
  total=$(printf '%s\n' "$out" | awk '/TOTAL PSS:/ {print $3}'); rss=$(printf '%s\n' "$out" | awk '/TOTAL PSS:/ {print $6}')
  face=$(call app_state '{"section":"face"}' 2>/dev/null | grep -o '"mode\\*":\\*"[a-z_0-9]*' | head -1 | sed 's/.*"//')
  [ -n "$total" ] || { fail "$state: could not read meminfo"; return 1; }
  printf '| %s | %s | %s | %s | %s | %s | %s | %s | %s |\n' "$state" "${face:-?}" "${total}" "${rss:-?}" "${java:-?}" "${native:-?}" "${gfx:-?}" "${code:-?}" "${other:-?}" >> "$ROWS"
  ok "$state: pid $p, PSS $((total / 1024)) MB, graphics $(( ${gfx:-0} / 1024 )) MB, native $(( ${native:-0} / 1024 )) MB, java $(( ${java:-0} / 1024 )) MB"
}

adb shell am start -n "$PKG/.MainActivity" >/dev/null 2>&1 && ok "activity launched" || fail "could not launch the activity"
sleep 8
snapshot "foreground"

if [ "$LIVE" = 1 ]; then
  echo ">> Tap the wave (bottom right) and talk to start a live conversation, then press Enter."
  read -r _
  snapshot "live"
fi

adb shell input keyevent KEYCODE_HOME && ok "sent HOME" || fail "could not send HOME"
echo ".. settling $SETTLE s in the background"; sleep "$SETTLE"
snapshot "backgrounded"

MEMTOTAL=$(adb shell grep MemTotal /proc/meminfo | tr -d '\r' | awk '{printf "%d", $2/1024}')
{
  echo "$START"
  echo "### Bench $LABEL (build $VERSION, phone $MEMTOTAL MB RAM)"
  echo
  echo "| State | Face | PSS KB | RSS KB | Java KB | Native KB | Graphics KB | Code KB | Private other KB |"
  echo "| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |"
  cat "$ROWS"
  echo
  echo "$END"
} > "$ROWS.md"

if [ -f "$DOC" ] && grep -q "$START" "$DOC"; then
  awk -v s="$START" -v e="$END" -v f="$ROWS.md" '
    $0 == s { while ((getline line < f) > 0) print line; skip = 1; next }
    $0 == e { skip = 0; next }
    !skip { print }' "$DOC" > "$DOC.new" && mv "$DOC.new" "$DOC" && ok "table replaced in docs/memory-pressure-test.md"
else
  { printf '\n## Memory bench (scripts/bench/memory.sh)\n\nLatest run; re-running replaces this block.\n\n'; cat "$ROWS.md"; } >> "$DOC" && ok "table appended to docs/memory-pressure-test.md"
fi
rm -f "$ROWS.md"
[ "$FAILED" = 0 ] && echo "ok   memory bench done" || { echo "FAIL memory bench had failures"; exit 1; }
