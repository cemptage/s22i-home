#!/usr/bin/env bash
#
# install.sh — put S22i Home on the bike.
#
#   1. Build:   ./gradlew :app:assembleStandardRelease
#   2. Copy app/build/outputs/apk/standard/release/*.apk into release/Hyperborea/apps/
#      (plus any extra APKs you want installed: SmartTube, Firefox, Aurora Store …)
#   3. adb connect <bike-ip>:5555
#   4. tools/s22i/install.sh
#
# Runs Hyperborea's own deploy script (installs APKs, disables the iFit apps that fight over
# the motor board and push firmware updates, reboots), then makes the S22i Home launcher the
# home screen and grants the overlay permission so the metrics bar can float over Netflix.
# Undo everything with tools/s22i/restore-ifit.sh.
set -euo pipefail
cd "$(dirname "$0")/../.."

PKG=com.nettarion.hyperborea
HOME_ACTIVITY="$PKG/org.s22ihome.app.launcher.HomeLauncherActivity"

ls release/Hyperborea/apps/*.apk >/dev/null 2>&1 || { echo "Put the built APK in release/Hyperborea/apps/ first."; exit 1; }

echo "== Saving the list of iFit packages (used by restore-ifit.sh)"
mkdir -p tools/s22i/state
adb shell pm list packages -u com.ifit | tr -d '\r' | sed 's/package://' > tools/s22i/state/ifit-packages.txt
adb shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null \
  | tr -d '\r' | tail -1 > tools/s22i/state/original-home.txt || true
echo "   $(wc -l < tools/s22i/state/ifit-packages.txt) package(s) recorded"

echo "== Running Hyperborea deploy"
release/Hyperborea/deploy.sh "$@"

echo "== Waiting for the console to finish booting"
adb wait-for-device
until [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; do sleep 2; done

echo "== Making S22i Home the home screen"
if adb shell "cmd package set-home-activity $HOME_ACTIVITY" 2>&1 | grep -qi success; then
  echo "   ✓ $HOME_ACTIVITY"
else
  echo "   ! Couldn't set it (Android < 7?). Press Home on the bike and choose “S22i Home” → Always."
fi

echo "== Granting overlay permission (metrics bar over other apps)"
adb shell appops set $PKG SYSTEM_ALERT_WINDOW allow && echo "   ✓ granted"

adb shell am start -n "$HOME_ACTIVITY" >/dev/null
echo
echo "Done. Next: open Strava on the home screen to connect your account."
