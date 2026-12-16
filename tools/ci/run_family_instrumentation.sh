#!/usr/bin/env bash
# CI: install APKs → grantbind (hard-fail) → connectedDebugAndroidTest → pull evidence.
# Invoked as a single script line by android-emulator-runner (per-line sh -c breaks if/fi).
# grantbind MUST run after the package is installed; pre-install grantbind is a no-op.
# Evidence is copied by the test to /data/local/tmp (survives post-test uninstall).
set -euo pipefail

ART="${RUNNER_TEMP:-/tmp}/widget-host-artifacts"
mkdir -p "$ART"
PKG=com.example.gauges
DURABLE=/data/local/tmp/batarei-widget-host

echo "== assemble + install debug APKs =="
gradle_retry() {
  local attempt=1
  local max=4
  local delay=8
  while true; do
    if "$@"; then return 0; fi
    local ec=$?
    if [ "$attempt" -ge "$max" ]; then return "$ec"; fi
    echo "gradle failed (exit=$ec); retry $attempt/$max after ${delay}s (Maven 429 soft)"
    sleep "$delay"
    attempt=$((attempt + 1))
    delay=$((delay * 2))
  done
}
gradle_retry ./gradlew --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest
adb install -r -t app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk

echo "== grantbind AFTER install (hard-fail, no || true) =="
if adb shell appwidget grantbind --package "$PKG" --user 0; then
  echo "grantbind via appwidget: ok"
elif adb shell cmd appwidget grantbind --package "$PKG" --user 0; then
  echo "grantbind via cmd appwidget: ok"
else
  echo "FATAL: grantbind failed for $PKG after install"
  exit 1
fi

adb shell rm -rf "$DURABLE"

set +e
gradle_retry ./gradlew --no-daemon :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.package=com.example.gauges \
  -Pandroid.experimental.testOptions.uninstallAfterRun=false
TEST_STATUS=$?
set -e

echo "== pull durable widget-host evidence =="
adb pull "$DURABLE" "$ART/" 2>/dev/null || true
adb pull /sdcard/Android/data/com.example.gauges/files/widget-host "$ART/app-files/" 2>/dev/null || true
adb pull /storage/emulated/0/Android/data/com.example.gauges/files/widget-host "$ART/app-files/" 2>/dev/null || true
echo "widget-host artifacts:"
ls -laR "$ART" || true
adb logcat -d -s FamilyWidgetHost:I FamilyWidgetHost:E | tail -n 80 || true

# Prefer durable path, then app-files fallback
EVID=""
for cand in \
  "$ART/batarei-widget-host/evidence.xml" \
  "$ART/evidence.xml" \
  "$ART/app-files/widget-host/evidence.xml" \
  "$ART/app-files/evidence.xml"
do
  if [ -f "$cand" ]; then EVID="$cand"; break; fi
done

if [ "$TEST_STATUS" -eq 0 ]; then
  if [ -z "$EVID" ]; then
    echo "FATAL: evidence.xml missing after green tests (uninstall likely wiped app files)"
    exit 1
  fi
  grep -q '>PASS<' "$EVID" || {
    echo "FATAL: evidence.xml gate is not PASS ($EVID)"
    cat "$EVID" || true
    exit 1
  }
  echo "evidence OK: $EVID"
fi

exit "$TEST_STATUS"
