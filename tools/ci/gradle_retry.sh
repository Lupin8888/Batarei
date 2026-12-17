#!/usr/bin/env bash
# Shared Gradle retry helpers for CI.
# Critical Bash rule: after `if cmd; then ...; fi` with a failing cmd and no else,
# `$?` is 0. Capture status inside `else` immediately, or assign right after cmd
# without wrapping it in a bare if/fi. Never leave `set -e` enabled across a
# nonzero return when the caller had `set +e`.
#
# Live streaming: tee to the log (and stdout) so Actions is not silent for tens
# of minutes. Exit status comes from PIPESTATUS[0] (the command), not tee.

# Returns 0 if log looks like a transient dependency/network failure worth retrying.
# Returns 1 for test assertion failures and other non-retryable errors.
is_transient_gradle_failure() {
  local log=$1
  # Never retry real host-view / instrumentation assertion failures.
  if grep -Eqi \
    'GATE FAIL|Tests on emulator.*failed|instrumentation.*failed|FAILED.*FamilyWidget' \
    "$log"; then
    return 1
  fi
  # Robolectric downloads often fail as AssertionError@MavenArtifactFetcher + "failing tests".
  # Treat that network flake as transient (PR sibling build already green on same SHA).
  # FileNotFoundException is the common Robolectric Maven mirror miss (not an assertion).
  if grep -Eqi 'MavenArtifactFetcher' "$log" && \
    grep -Eqi 'IOException|FileNotFoundException|Could not download|Connection|UnknownHost|SocketTimeout|status code 429|Too Many Requests' "$log"; then
    return 0
  fi
  # Other real unit-test assertion failures are not transient.
  if grep -Eqi \
    'There were failing tests|AssertionError' \
    "$log"; then
    return 1
  fi
  # Match status-code 429 explicitly — do not match the digits "429" in unrelated text.
  grep -Eqi \
    'Too Many Requests|Received status code 429|status code 429|Could not GET|Could not HEAD|Could not resolve|Connection reset|Connection timed out|SocketTimeout|UnknownHostException|Temporary failure in name resolution|503 Service|502 Bad Gateway|Received status code 5[0-9][0-9]' \
    "$log"
}

# Run "$@" streaming stdout/stderr live; return command exit code (not tee's).
# Use process substitution (not a pipe) so shell-function state survives and
# $? is the command's status. Optional GRADLE_ATTEMPT_TIMEOUT_SEC (0=off; default 1200).
# `timeout` cannot wrap shell functions — skipped when $1 is a function.
_run_streaming() {
  local log=$1
  shift
  local timeout_s="${GRADLE_ATTEMPT_TIMEOUT_SEC:-1200}"
  local ec
  set +e
  if [ "$timeout_s" != "0" ] \
    && command -v timeout >/dev/null 2>&1 \
    && [ "$(type -t "$1" 2>/dev/null || true)" != "function" ]; then
    # External binary: timeout + process-substitution tee (preserve cmd status).
    timeout --foreground -k 30s "${timeout_s}s" "$@" > >(tee "$log") 2>&1
    ec=$?
    # Flush tee only — bare `wait` would also wait for unrelated jobs (e.g. the
    # pre-timeout dump sleeper in run_family_instrumentation.sh) and stall ~19m.
    sleep 1
  else
    "$@" > >(tee "$log") 2>&1
    ec=$?
    sleep 1
  fi
  return "$ec"
}

# Run command; on failure retry only when the log shows a transient Maven/network error.
# Always returns the real nonzero exit code when giving up (never masks as 0).
# Optional GRADLE_RETRY_PRE_HOOK runs (eval) before each attempt (e.g. clear evidence).
gradle_retry_transient() {
  local attempt=1
  local max="${GRADLE_RETRY_MAX:-6}"
  local delay="${GRADLE_RETRY_DELAY:-15}"
  local delay_cap="${GRADLE_RETRY_DELAY_CAP:-120}"
  local log ec had_errexit=0
  [ -o errexit ] && had_errexit=1
  log=$(mktemp)
  while true; do
    if [ -n "${GRADLE_RETRY_PRE_HOOK:-}" ]; then
      set +e
      eval "$GRADLE_RETRY_PRE_HOOK"
      set -e
      if [ "$had_errexit" -eq 0 ]; then set +e; fi
    fi
    echo "== gradle_retry attempt $attempt/$max start $(date -u +%Y-%m-%dT%H:%M:%SZ) cmd: $* =="
    set +e
    _run_streaming "$log" "$@"
    ec=$?
    if [ "$had_errexit" -eq 1 ]; then set -e; else set +e; fi
    echo "== gradle_retry attempt $attempt end exit=$ec $(date -u +%Y-%m-%dT%H:%M:%SZ) =="
    if [ "$ec" -eq 0 ]; then
      rm -f "$log"
      return 0
    fi
    if [ "$ec" -eq 124 ]; then
      echo "DIAG: command timed out after ${GRADLE_ATTEMPT_TIMEOUT_SEC:-1200}s (exit 124)"
      echo "DIAG: last 40 log lines:"
      tail -n 40 "$log" || true
    fi
    # Probe transient with errexit off so grep miss does not abort.
    set +e
    is_transient_gradle_failure "$log"
    local transient=$?
    if [ "$had_errexit" -eq 1 ]; then set -e; else set +e; fi
    # Do not treat bare timeout (124) as transient unless the log also shows Maven/network.
    if [ "$attempt" -lt "$max" ] && [ "$transient" -eq 0 ]; then
      echo "transient gradle failure (exit=$ec); retry $attempt/$max after ${delay}s"
      sleep "$delay"
      attempt=$((attempt + 1))
      delay=$((delay * 2))
      if [ "$delay" -gt "$delay_cap" ]; then delay="$delay_cap"; fi
      : >"$log"
      continue
    fi
    if [ "$transient" -eq 0 ]; then
      echo "gradle failure exit=$ec (attempts=$attempt; transient Maven/network but retries exhausted)"
    else
      echo "gradle failure exit=$ec (attempts=$attempt; not transient)"
    fi
    rm -f "$log"
    return "$ec"
  done
}
