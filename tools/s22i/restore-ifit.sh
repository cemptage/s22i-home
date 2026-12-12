#!/usr/bin/env bash
#
# restore-ifit.sh — give the bike back to iFit. Re-enables every com.ifit.* package,
# hands HOME back to iFit's launcher, and (optionally) uninstalls S22i Home.
#
#   tools/s22i/restore-ifit.sh            # keep S22i Home installed but inactive
#   tools/s22i/restore-ifit.sh --uninstall
set -uo pipefail
cd "$(dirname "$0")/../.."
PKG=com.nettarion.hyperborea

adb get-state >/dev/null 2>&1 || { echo "No device. Run: adb connect <bike-ip>:5555"; exit 1; }

echo "== Stopping S22i Home so it releases the motor board"
adb shell am force-stop $PKG

LIST=tools/s22i/state/ifit-packages.txt
if [ -s "$LIST" ]; then PKGS=$(cat "$LIST"); else
  # Hidden or disabled packages still show with -u (include uninstalled-for-user).
  PKGS=$(adb shell pm list packages -u com.ifit | tr -d '\r' | sed 's/package://')
fi
echo "== Re-enabling iFit packages"
for p in $PKGS; do
  adb shell pm enable "$p" >/dev/null 2>&1 || true
  adb shell pm unhide "$p" >/dev/null 2>&1 || true
  echo "   $p"
done

echo "== Home screen back to iFit"
IFIT_HOME=$(adb shell "cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME" 2>/dev/null \
  | tr -d '\r' | grep -oE '^com\.ifit\.[A-Za-z0-9_.]+/[A-Za-z0-9_.]+' | head -1)
[ -z "$IFIT_HOME" ] && IFIT_HOME=$(cat tools/s22i/state/original-home.txt 2>/dev/null)
if [ -n "$IFIT_HOME" ] && adb shell "cmd package set-home-activity $IFIT_HOME" 2>&1 | grep -qi success; then
  echo "   ✓ $IFIT_HOME"
else
  echo "   (couldn't set it directly — press Home on the bike and pick the iFit launcher)"
fi

if [ "${1:-}" = "--uninstall" ]; then
  adb uninstall $PKG && echo "== S22i Home uninstalled"
fi

echo "== Rebooting"
adb reboot
echo "Done. iFit may update itself on first boot."
