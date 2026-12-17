#!/usr/bin/env bash
# CI: install APKs → grantbind (hard-fail) → connectedDebugAndroidTest → pull evidence.
# Invoked as a single script line by android-emulator-runner (per-line sh -c breaks if/fi).
# grantbind MUST run after the package is installed; pre-install grantbind is a no-op.
# Evidence is copied by the test to /data/local/tmp (survives post-test uninstall).
# Incomplete suites (timeout 124) never become success even if host evidence.xml says PASS.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
# shellcheck source=gradle_retry.sh
source "$ROOT/tools/ci/gradle_retry.sh"
# shellcheck source=evidence_gate.sh
source "$ROOT/tools/ci/evidence_gate.sh"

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

dump_hang_diagnostics() {
  local tag=$1
  echo "== hang diagnostics ($tag) $(date -u +%Y-%m-%dT%H:%M:%SZ) =="
  adb devices -l || true
  adb shell "ps -A" 2>/dev/null | grep -E 'gauges|instrument|testserver' || true
  # SIGQUIT → Dalvik/ART thread dump into logcat (best-effort).
  for p in $(adb shell pidof "$PKG" 2>/dev/null | tr -d '\r'); do
    echo "DIAG: kill -3 $p ($PKG)"
    adb shell "kill -3 $p" 2>/dev/null || true
  done
  for p in $(adb shell pidof "${PKG}.test" 2>/dev/null | tr -d '\r'); do
    echo "DIAG: kill -3 $p (${PKG}.test)"
    adb shell "kill -3 $p" 2>/dev/null || true
  done
  sleep 2
  adb logcat -d -t 250 \
    -s FamilyWidgetHost:I FamilyWidgetHost:E AndroidRuntime:E ActivityManager:I \
   dalvikvm:I art:I | tee "$ART/hang-diagnostics-$tag.log" || true
  echo "== end hang diagnostics ($tag) =="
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
# Pre-timeout dump so a 20m hang leaves thread/logcat evidence.
DUMP_WAIT=$((GRADLE_ATTEMPT_TIMEOUT_SEC - 40))
if [ "$DUMP_WAIT" -lt 30 ]; then DUMP_WAIT=30; fi
(
  sleep "$DUMP_WAIT"
  dump_hang_diagnostics "pre-timeout"
) &
DUMP_PID=$!

# Wipe evidence before every attempt (including transient retries).
export GRADLE_RETRY_PRE_HOOK='clear_attempt_evidence'
set +e
gradle_retry_transient ./gradlew --no-daemon :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.package=com.example.gauges \
  -Pandroid.experimental.testOptions.uninstallAfterRun=false
TEST_STATUS=$?
set -e
unset GRADLE_RETRY_PRE_HOOK
# Stop pre-timeout sleeper promptly — a bare kill on the subshell leaves `sleep`
# running and `wait` blocks ~DUMP_WAIT (~19m) after every quick finish/fail.
pkill -P "$DUMP_PID" 2>/dev/null || true
kill "$DUMP_PID" 2>/dev/null || true
wait "$DUMP_PID" 2>/dev/null || true
echo "== connected finished exit=$TEST_STATUS $(date -u +%Y-%m-%dT%H:%M:%SZ) =="

if [ "$TEST_STATUS" -eq 124 ]; then
  dump_hang_diagnostics "post-timeout"
fi

echo "== promote app-files evidence to durable via host adb (no in-test UiAutomation) =="
# uninstallAfterRun=false keeps app external files; host shell can copy to /data/local/tmp.
APP_WH="/storage/emulated/0/Android/data/$PKG/files/widget-host"
adb shell "mkdir -p $DURABLE" 2>/dev/null || true
adb shell "cp -a $APP_WH/. $DURABLE/" 2>/dev/null || true
adb shell "chmod -R a+rX $DURABLE" 2>/dev/null || true
adb shell "ls -la $DURABLE" 2>/dev/null || true

echo "== pull durable widget-host evidence (this attempt only) =="
adb pull "$DURABLE" "$ART/" 2>/dev/null || true
adb pull /sdcard/Android/data/com.example.gauges/files/widget-host "$ART/app-files/" 2>/dev/null || true
adb pull /storage/emulated/0/Android/data/com.example.gauges/files/widget-host "$ART/app-files/" 2>/dev/null || true
echo "widget-host artifacts:"
ls -laR "$ART" || true
adb logcat -d -s FamilyWidgetHost:I FamilyWidgetHost:E FamilyAndroidJUnitRunner:I | tee "$ART/family-widget-host-logcat.txt" | tail -n 80 || true

EVID=""
for cand in \
  "$ART/batarei-widget-host/evidence.xml" \
  "$ART/evidence.xml" \
  "$ART/app-files/widget-host/evidence.xml" \
  "$ART/app-files/evidence.xml"
do
  if [ -f "$cand" ]; then EVID="$cand"; break; fi
done

set +e
decide_connected_exit "$TEST_STATUS" "$EVID"
FINAL=$?
set -e
exit "$FINAL"
