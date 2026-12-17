#!/usr/bin/env bash
# Deterministic self-test for gradle_retry_transient status capture + transient filter.
# 1) Persistent exit 7 must remain nonzero after retries exhausted.
# 2) One transient fail then success must return 0.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
# shellcheck source=gradle_retry.sh
source "$ROOT/tools/ci/gradle_retry.sh"

export GRADLE_RETRY_MAX=3
export GRADLE_RETRY_DELAY=0
export GRADLE_RETRY_DELAY_CAP=1
export GRADLE_ATTEMPT_TIMEOUT_SEC=0
unset GRADLE_RETRY_PRE_HOOK

echo "== self-test: persistent exit 7 stays nonzero =="
always7() {
  echo "permanent failure (not a Maven 429)"
  return 7
}
set +e
gradle_retry_transient always7
ec=$?
set -e
if [ "$ec" -eq 0 ]; then
  echo "FAIL: expected nonzero, got 0 (status-capture bug)"
  exit 1
fi
if [ "$ec" -ne 7 ]; then
  echo "FAIL: expected exit 7, got $ec"
  exit 1
fi
echo "OK: persistent exit 7 → $ec"

echo "== self-test: streaming preserves nonzero (PIPESTATUS) =="
stream_fail() {
  echo "line-before-fail"
  return 3
}
set +e
gradle_retry_transient stream_fail
stream_ec=$?
set -e
if [ "$stream_ec" -ne 3 ]; then
  echo "FAIL: streaming expected exit 3, got $stream_ec"
  exit 1
fi
echo "OK: streaming preserves exit 3"

echo "== self-test: bare if/fi must not be used for status (document bug) =="
buggy_retry_demo() {
  local attempt=1 max=2
  while true; do
    if "$@"; then return 0; fi
    local ec=$?
    if [ "$attempt" -ge "$max" ]; then return "$ec"; fi
    attempt=$((attempt + 1))
  done
}
set +e
buggy_retry_demo always7
buggy_ec=$?
set -e
if [ "$buggy_ec" -eq 0 ]; then
  echo "OK: confirmed bare if/fi masks exit 7 as 0 (bug we fixed)"
else
  echo "NOTE: this bash returned buggy_ec=$buggy_ec (still must not use bare if/fi)"
fi

echo "== self-test: else-capture returns real status =="
else_capture() {
  if (exit 7); then
    return 0
  else
    local ec=$?
    return "$ec"
  fi
}
set +e
else_capture
else_ec=$?
set -e
if [ "$else_ec" -ne 7 ]; then
  echo "FAIL: else-capture expected 7, got $else_ec"
  exit 1
fi
echo "OK: else-immediate capture → $else_ec"

echo "== self-test: transient fail then success → 0 =="
n=0
transient_then_ok() {
  n=$((n + 1))
  if [ "$n" -eq 1 ]; then
    echo "Could not GET 'https://repo.maven.apache.org/...'. Received status code 429 from server: Too Many Requests"
    return 1
  fi
  echo "BUILD SUCCESSFUL"
  return 0
}
set +e
gradle_retry_transient transient_then_ok
ok_ec=$?
set -e
if [ "$ok_ec" -ne 0 ]; then
  echo "FAIL: expected 0 after transient retry, got $ok_ec"
  exit 1
fi
echo "OK: transient then success → 0"

echo "== self-test: assertion failure is NOT retried =="
assert_calls=0
assertion_fail() {
  assert_calls=$((assert_calls + 1))
  echo "There were failing tests. See the report."
  echo "java.lang.AssertionError: GATE FAIL"
  return 1
}
set +e
gradle_retry_transient assertion_fail
assert_ec=$?
set -e
if [ "$assert_ec" -eq 0 ]; then
  echo "FAIL: assertion failure masked as success"
  exit 1
fi
if [ "$assert_calls" -ne 1 ]; then
  echo "FAIL: assertion failure was retried ($assert_calls calls); must not retry"
  exit 1
fi
echo "OK: assertion failure not retried (calls=$assert_calls, exit=$assert_ec)"

echo "== self-test: MavenArtifactFetcher IOException IS retried =="
mav_calls=0
maven_fetch_flake() {
  mav_calls=$((mav_calls + 1))
  if [ "$mav_calls" -eq 1 ]; then
    echo "There were failing tests. See the report."
    echo "java.lang.AssertionError at MavenArtifactFetcher.java:129"
    echo "Caused by: java.io.IOException: Could not download"
    return 1
  fi
  echo "BUILD SUCCESSFUL"
  return 0
}
set +e
gradle_retry_transient maven_fetch_flake
mav_ec=$?
set -e
if [ "$mav_ec" -ne 0 ]; then
  echo "FAIL: MavenArtifactFetcher flake expected retry→0, got $mav_ec"
  exit 1
fi
if [ "$mav_calls" -ne 2 ]; then
  echo "FAIL: expected 2 calls for MavenArtifactFetcher flake, got $mav_calls"
  exit 1
fi
echo "OK: MavenArtifactFetcher flake retried (calls=$mav_calls, exit=$mav_ec)"

echo "== self-test: MavenArtifactFetcher FileNotFoundException IS retried =="
fnf_calls=0
maven_fnf_flake() {
  fnf_calls=$((fnf_calls + 1))
  if [ "$fnf_calls" -eq 1 ]; then
    echo "There were failing tests. See the report."
    echo "java.lang.AssertionError at MavenArtifactFetcher.java:129"
    echo "Caused by: java.io.FileNotFoundException at HttpURLConnection.java:2055"
    return 1
  fi
  echo "BUILD SUCCESSFUL"
  return 0
}
set +e
gradle_retry_transient maven_fnf_flake
fnf_ec=$?
set -e
if [ "$fnf_ec" -ne 0 ]; then
  echo "FAIL: MavenArtifactFetcher FileNotFound expected retry→0, got $fnf_ec"
  exit 1
fi
if [ "$fnf_calls" -ne 2 ]; then
  echo "FAIL: expected 2 calls for FileNotFound flake, got $fnf_calls"
  exit 1
fi
echo "OK: MavenArtifactFetcher FileNotFound flake retried (calls=$fnf_calls, exit=$fnf_ec)"

echo "ALL gradle_retry self-tests PASS"
