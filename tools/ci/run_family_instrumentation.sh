#!/usr/bin/env bash
# CI: install APKs → grantbind (hard-fail) → connectedDebugAndroidTest → pull evidence.
# Invoked as a single script line by android-emulator-runner (per-line sh -c breaks if/fi).
# grantbind MUST run after the package is installed; pre-install grantbind is a no-op.
set -euo pipefail

ART="${RUNNER_TEMP:-/tmp}/widget-host-artifacts"
mkdir -p "$ART"
PKG=com.example.gauges

echo "== assemble + install debug APKs =="
./gradlew --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest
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

set +e
./gradlew --no-daemon :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.package=com.example.gauges
TEST_STATUS=$?
set -e

adb pull /sdcard/Android/data/com.example.gauges/files/widget-host "$ART/" 2>/dev/null \
  || adb pull /storage/emulated/0/Android/data/com.example.gauges/files/widget-host "$ART/" 2>/dev/null \
  || true
echo "widget-host artifacts:"
ls -laR "$ART" || true

if [ "$TEST_STATUS" -eq 0 ]; then
  EVID=""
  if [ -f "$ART/widget-host/evidence.xml" ]; then
    EVID="$ART/widget-host/evidence.xml"
  elif [ -f "$ART/evidence.xml" ]; then
    EVID="$ART/evidence.xml"
  else
    echo "FATAL: evidence.xml missing after green tests"
    exit 1
  fi
  grep -q '>PASS<' "$EVID" || {
    echo "FATAL: evidence.xml gate is not PASS"
    cat "$EVID" || true
    exit 1
  }
fi

exit "$TEST_STATUS"
