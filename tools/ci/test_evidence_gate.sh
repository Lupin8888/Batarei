#!/usr/bin/env bash
# Regression: timeout (124) + fresh host PASS XML must remain FAIL (incomplete suite).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
# shellcheck source=evidence_gate.sh
source "$ROOT/tools/ci/evidence_gate.sh"

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

pass_xml="$tmp/evidence.xml"
cat >"$pass_xml" <<'XML'
<?xml version="1.0" encoding="UTF-8"?><familyWidgetHostEvidence><gate>PASS</gate><appWidgetId>3</appWidgetId><digestInitial81>aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa</digestInitial81><digestChanged22>bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb</digestChanged22><digestOffline>cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc</digestOffline></familyWidgetHostEvidence>
XML

echo "== self-test: 124 + fresh PASS XML must stay FAIL =="
set +e
decide_connected_exit 124 "$pass_xml"
ec=$?
set -e
if [ "$ec" -eq 0 ]; then
  echo "FAIL: 124+PASS was accepted as success (incomplete suite masked)"
  exit 1
fi
if [ "$ec" -ne 124 ]; then
  echo "FAIL: expected exit 124 preserved, got $ec"
  exit 1
fi
echo "OK: 124+fresh PASS → exit 124 (not 0)"

echo "== self-test: green runner + real PASS → 0 =="
set +e
decide_connected_exit 0 "$pass_xml"
ok=$?
set -e
if [ "$ok" -ne 0 ]; then
  echo "FAIL: expected 0 for green+PASS, got $ok"
  exit 1
fi
echo "OK: exit 0 + real PASS → 0"

echo "== self-test: exit 1 + PASS XML → FATAL 1 (stale mask) =="
set +e
decide_connected_exit 1 "$pass_xml"
stale=$?
set -e
if [ "$stale" -eq 0 ]; then
  echo "FAIL: stale PASS masked exit 1"
  exit 1
fi
echo "OK: exit 1 + PASS → nonzero ($stale)"

echo "ALL evidence_gate self-tests PASS"
