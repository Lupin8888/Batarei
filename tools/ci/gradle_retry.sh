#!/usr/bin/env bash
# Shared Gradle retry helpers for CI.
# Critical Bash rule: after `if cmd; then ...; fi` with a failing cmd and no else,
# `$?` is 0. Capture status inside `else` immediately, or assign right after cmd
# without wrapping it in a bare if/fi. Never leave `set -e` enabled across a
# nonzero return when the caller had `set +e`.

# Returns 0 if log looks like a transient dependency/network failure worth retrying.
# Returns 1 for test assertion failures and other non-retryable errors.
is_transient_gradle_failure() {
  local log=$1
  # Never retry real instrumentation / assertion failures.
  if grep -Eqi \
    'There were failing tests|AssertionError|Tests on emulator.*failed|GATE FAIL|instrumentation.*failed|FAILED.*FamilyWidget' \
    "$log"; then
    return 1
  fi
  # Match status-code 429 explicitly — do not match the digits "429" in unrelated text.
  grep -Eqi \
    'Too Many Requests|Received status code 429|status code 429|Could not GET|Could not HEAD|Could not resolve|Connection reset|Connection timed out|SocketTimeout|UnknownHostException|Temporary failure in name resolution|503 Service|502 Bad Gateway|Received status code 5[0-9][0-9]' \
    "$log"
}

# Run command; on failure retry only when the log shows a transient Maven/network error.
# Always returns the real nonzero exit code when giving up (never masks as 0).
gradle_retry_transient() {
  local attempt=1
  local max="${GRADLE_RETRY_MAX:-4}"
  local delay="${GRADLE_RETRY_DELAY:-8}"
  local log ec had_errexit=0
  [ -o errexit ] && had_errexit=1
  log=$(mktemp)
  while true; do
    set +e
    "$@" >"$log" 2>&1
    ec=$?
    if [ "$had_errexit" -eq 1 ]; then set -e; else set +e; fi
    cat "$log" || true
    if [ "$ec" -eq 0 ]; then
      rm -f "$log"
      return 0
    fi
    # Probe transient with errexit off so grep miss does not abort.
    set +e
    is_transient_gradle_failure "$log"
    local transient=$?
    if [ "$had_errexit" -eq 1 ]; then set -e; else set +e; fi
    if [ "$attempt" -lt "$max" ] && [ "$transient" -eq 0 ]; then
      echo "transient gradle failure (exit=$ec); retry $attempt/$max after ${delay}s"
      sleep "$delay"
      attempt=$((attempt + 1))
      delay=$((delay * 2))
      : >"$log"
      continue
    fi
    echo "gradle failure exit=$ec (attempts=$attempt; not transient or retries exhausted)"
    rm -f "$log"
    return "$ec"
  done
}
