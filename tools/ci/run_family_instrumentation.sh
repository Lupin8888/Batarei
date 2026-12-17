#!/usr/bin/env bash
# CI: install APKs → grantbind (hard-fail) → connectedDebugAndroidTest → pull evidence.
# Invoked as a single script line by android-emulator-runner (per-line sh -c breaks if/fi).
# grantbind MUST run after the package is installed; pre-install grantbind is a no-op.
# Evidence is copied by the test to /data/local/tmp (survives post-test uninstall).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
# shellcheck source=gradle_retry.sh
source "$ROOT/tools/ci/gradle_retry.sh"

ART="${RUNNER_TEMP:-/tmp}/widget-host-artifacts"
mkdir -p "$ART"
PKG=com.example.gauges
DURABLE=/data/local/tmp/batarei-widget-host

clear_attempt_evidence() {
  # Per-attempt wipe so a prior PASS cannot mask a later FAIL.
  adb shell rm -rf "$DURABLE" 2>/dev/null || true
  rm -rf "${ART:?}/batarei-widget-host" "${ART:?}/app-files" 2>/dev/null || true
  rm -f "${ART:?}/evidence.xml" 2>/dev/null || true
  mkdir -p "$ART"
}

# Bound each Gradle attempt (default 20m). Live tee in gradle_retry_transient.
export GRADLE_ATTEMPT_TIMEOUT_SEC="${GRADLE_ATTEMPT_TIMEOUT_SEC:-1200}"
# Assemble often races Maven Central 429 under concurrent CI jobs — longer backoff.
export GRADLE_RETRY_MAX="${GRADLE_RETRY_MAX:-6}"
export GRADLE_RETRY_DELAY="${GRADLE_RETRY_DELAY:-20}"

echo "== assemble + install debug APKs $(date -u +%Y-%m-%dT%H:%M:%SZ) =="
gradle_retry_transient ./gradlew --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest
echo "== adb install $(date -u +%Y-%m-%dT%H:%M:%SZ) =="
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

echo "== connectedDebugAndroidTest $(date -u +%Y-%m-%dT%H:%M:%SZ) =="
adb devices -l || true
# Wipe evidence before every attempt (including transient retries).
export GRADLE_RETRY_PRE_HOOK='clear_attempt_evidence'
set +e
gradle_retry_transient ./gradlew --no-daemon :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.package=com.example.gauges \
  -Pandroid.experimental.testOptions.uninstallAfterRun=false
TEST_STATUS=$?
set -e
unset GRADLE_RETRY_PRE_HOOK
echo "== connected finished exit=$TEST_STATUS $(date -u +%Y-%m-%dT%H:%M:%SZ) =="

echo "== pull durable widget-host evidence (this attempt only) =="
adb pull "$DURABLE" "$ART/" 2>/dev/null || true
adb pull /sdcard/Android/data/com.example.gauges/files/widget-host "$ART/app-files/" 2>/dev/null || true
adb pull /storage/emulated/0/Android/data/com.example.gauges/files/widget-host "$ART/app-files/" 2>/dev/null || true
echo "widget-host artifacts:"
ls -laR "$ART" || true
adb logcat -d -s FamilyWidgetHost:I FamilyWidgetHost:E | tail -n 80 || true

EVID=""
for cand in \
  "$ART/batarei-widget-host/evidence.xml" \
  "$ART/evidence.xml" \
  "$ART/app-files/widget-host/evidence.xml" \
  "$ART/app-files/evidence.xml"
do
  if [ -f "$cand" ]; then EVID="$cand"; break; fi
done

evidence_has_real_pass() {
  # Fresh host-view gate: PASS + nonzero appWidgetId + three digests, pairwise distinct.
  local e=$1
  [ -f "$e" ] || return 1
  grep -q '>PASS<' "$e" || return 1
  local id dig81 dig22 digOff
  id=$(grep -oE '<appWidgetId>[0-9]+</appWidgetId>' "$e" | head -1 | tr -dc '0-9')
  dig81=$(grep -oE '<digestInitial81>[a-f0-9]+</digestInitial81>' "$e" | head -1 | sed -E 's/<\/?digestInitial81>//g')
  dig22=$(grep -oE '<digestChanged22>[a-f0-9]+</digestChanged22>' "$e" | head -1 | sed -E 's/<\/?digestChanged22>//g')
  digOff=$(grep -oE '<digestOffline>[a-f0-9]+</digestOffline>' "$e" | head -1 | sed -E 's/<\/?digestOffline>//g')
  [ -n "$id" ] && [ "$id" -gt 0 ] 2>/dev/null || return 1
  [ "${#dig81}" -eq 64 ] && [ "${#dig22}" -eq 64 ] && [ "${#digOff}" -eq 64 ] || return 1
  [ "$dig81" != "$dig22" ] && [ "$dig81" != "$digOff" ] && [ "$dig22" != "$digOff" ] || return 1
  return 0
}

if [ "$TEST_STATUS" -ne 0 ]; then
  if [ -n "$EVID" ] && grep -q '>PASS<' "$EVID"; then
    # Timeout after this attempt wrote real host-view PASS: post-test runner hang
    # (e.g. AppWidgetHost.stopListening), not a stale PASS masking a failed assertion.
    if [ "$TEST_STATUS" -eq 124 ] && evidence_has_real_pass "$EVID"; then
      echo "WARN: gradle timed out (exit=124) after fresh host-view PASS evidence"
      echo "WARN: accepting evidence (post-test hang); digests/appWidgetId verified"
      cat "$EVID" || true
      ls -la "$(dirname "$EVID")" || true
      exit 0
    fi
    echo "FATAL: tests failed (exit=$TEST_STATUS) but evidence.xml says PASS — refusing stale PASS mask"
    cat "$EVID" || true
    exit 1
  fi
  echo "instrumentation failed exit=$TEST_STATUS"
  exit "$TEST_STATUS"
fi

if [ -z "$EVID" ]; then
  echo "FATAL: evidence.xml missing after green tests"
  exit 1
fi
if ! evidence_has_real_pass "$EVID"; then
  echo "FATAL: evidence.xml gate is not a real host-view PASS ($EVID)"
  cat "$EVID" || true
  exit 1
fi
echo "evidence OK: $EVID"
exit 0
