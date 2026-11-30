#!/usr/bin/env bash
# Regenerates the README/store screenshots from a connected device.
# Deliberately triggered from inside Sovervox itself, so the backdrop is the
# app's own dark UI instead of the phone's wallpaper.
set -euo pipefail

SERIAL="${1:-$(/usr/sbin/adb devices | awk 'NR>1 && $2=="device"{print $1; exit}')}"
[ -n "$SERIAL" ] || { echo "no device" >&2; exit 1; }
ADB=(/usr/sbin/adb -s "$SERIAL")
OUT="$(cd "$(dirname "$0")/.." && pwd)/docs/screenshots"
mkdir -p "$OUT"

grab() { "${ADB[@]}" shell 'screencap -p /data/local/tmp/shot.png' >/dev/null 2>&1; "${ADB[@]}" pull /data/local/tmp/shot.png "$1" >/dev/null; }

"${ADB[@]}" shell input keyevent 224
"${ADB[@]}" shell wm dismiss-keyguard
sleep 1

"${ADB[@]}" shell am start -n app.sovervox.assistant/.ui.MainActivity >/dev/null 2>&1
sleep 3
grab "$OUT/01-app.png"

"${ADB[@]}" shell input keyevent 219
sleep 3
grab "$OUT/02-overlay.png"

echo "wrote $OUT/01-app.png and $OUT/02-overlay.png"
