#!/usr/bin/env bash
# Shared host-view evidence checks for CI. Sourced by run_family_instrumentation.sh
# and test_evidence_gate.sh. Does not accept incomplete suites as success.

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

# Decide final CI exit after connectedDebugAndroidTest.
# Partial host PASS evidence is preserved for artifacts but NEVER upgrades a nonzero
# runner status (including timeout 124) to success — incomplete suite stays FAIL.
decide_connected_exit() {
  local test_status=$1
  local evid=${2:-}
  if [ "$test_status" -ne 0 ]; then
    if [ -n "$evid" ] && [ -f "$evid" ] && grep -q '>PASS<' "$evid"; then
      if [ "$test_status" -eq 124 ] && evidence_has_real_pass "$evid"; then
        echo "PARTIAL: host-view evidence PASS but suite incomplete (exit=124 timeout)"
        echo "PARTIAL: preserving evidence as artifact only — refusing to treat as full PASS"
        cat "$evid" || true
        return 124
      fi
      echo "FATAL: tests failed (exit=$test_status) but evidence.xml says PASS — refusing stale PASS mask"
      cat "$evid" || true
      return 1
    fi
    echo "instrumentation failed exit=$test_status"
    return "$test_status"
  fi
  if [ -z "$evid" ] || [ ! -f "$evid" ]; then
    echo "FATAL: evidence.xml missing after green tests"
    return 1
  fi
  if ! evidence_has_real_pass "$evid"; then
    echo "FATAL: evidence.xml gate is not a real host-view PASS ($evid)"
    cat "$evid" || true
    return 1
  fi
  echo "evidence OK: $evid"
  return 0
}
