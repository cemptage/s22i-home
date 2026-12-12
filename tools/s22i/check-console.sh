#!/usr/bin/env bash
#
# check-console.sh — read-only report on what this console can run. Changes nothing.
#
#   adb connect <bike-ip>:5555     # or USB
#   tools/s22i/check-console.sh
#
# Answers: which Android version (decides YouTube/Netflix/Zwift app support), whether Widevine
# DRM is present (Netflix/Prime/Disney+), whether BLE peripheral mode works (Zwift pairing over
# Bluetooth), whether the FitPro motor board is visible on USB, and which iFit packages exist.
set -uo pipefail

sh() { adb shell "$@" 2>/dev/null | tr -d '\r'; }
row() { printf '  %-28s %s\n' "$1" "$2"; }

adb get-state >/dev/null 2>&1 || { echo "No device. Run: adb connect <bike-ip>:5555"; exit 1; }

REL=$(sh getprop ro.build.version.release)
SDK=$(sh getprop ro.build.version.sdk)
echo "Console"
row "Model" "$(sh getprop ro.product.model) ($(sh getprop ro.product.device))"
row "Android" "$REL (API $SDK)"
row "Build" "$(sh getprop ro.build.display.id)"
row "ABI" "$(sh getprop ro.product.cpu.abi)"
row "Screen" "$(sh wm size | sed 's/Physical size: //')"
row "Free storage (/data)" "$(sh df -h /data | awk 'NR==2{print $4}')"

echo
echo "Hardware link"
if sh 'ls /sys/bus/usb/devices/*/idVendor' >/dev/null; then
  if sh 'cat /sys/bus/usb/devices/*/idVendor' | grep -qi '^213c$'; then
    row "FitPro board (USB 213c)" "present ✓"
  else
    row "FitPro board (USB 213c)" "not seen (it re-enumerates every ~20 s; re-run if unsure)"
  fi
fi

echo
echo "Streaming / DRM"
DRM=$(sh dumpsys media.drm)
if echo "$DRM" | grep -qi 'widevine\|edef8ba9'; then
  row "Widevine" "present ✓"
else
  row "Widevine" "not found ✗  (Netflix/Prime/Disney+ apps will refuse to play)"
fi
row "Google Play services" "$(sh pm list packages com.google.android.gms | grep -q gms && echo installed || echo 'absent (use Aurora Store / sideload)')"
if [ "${SDK:-0}" -lt 26 ]; then
  row "YouTube" "official app needs Android 8+ → use SmartTube or NewPipe"
else
  row "YouTube" "official app or SmartTube"
fi
if [ "${SDK:-0}" -lt 28 ]; then
  row "Zwift on the console" "no (needs Android 9+) → run Zwift elsewhere, pair over BLE/Wi-Fi"
else
  row "Zwift on the console" "possibly — 22\" landscape tablets work; performance varies"
fi

echo
echo "Bluetooth"
row "BLE peripheral (FTMS)" "$(sh dumpsys bluetooth_manager | grep -qi 'isLePeripheralModeSupported.*true\|LE peripheral.*true' && echo 'supported ✓' || echo 'unknown/unsupported — Wi-Fi (DirCon) pairing still works')"

echo
echo "Software"
row "Hyperborea / S22i Home" "$(sh pm list packages com.nettarion.hyperborea | head -1 | sed 's/package://' || true)"
row "Home activity" "$(sh cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tail -1)"
echo "  iFit packages:"
sh pm list packages -d com.ifit | sed 's/package:/    disabled  /'
sh pm list packages -e com.ifit | sed 's/package:/    ENABLED   /'
