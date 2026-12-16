#!/usr/bin/env bash
# CI: grantbind (hard-fail) + connectedDebugAndroidTest + pull widget-host evidence.
# Invoked as a single script line by android-emulator-runner (per-line sh -c breaks if/fi).
set -euo pipefail

ART="${RUNNER_TEMP:-/tmp}/widget-host-artifacts"
mkdir -p "$ART"

echo "== grantbind (hard-fail, no || true) =="
if adb shell appwidget grantbind --package com.example.gauges --user 0; then
  echo "grantbind via appwidget: ok"
elif adb shell cmd appwidget grantbind --package com.example.gauges --user 0; then
  echo "grantbind via cmd appwidget: ok"
else
  echo "FATAL: grantbind failed for com.example.gauges"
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
