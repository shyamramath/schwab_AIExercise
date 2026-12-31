#!/usr/bin/env bash
#
# Drives the three demo scenarios through the orchestrator end to end and prints the
# stage-by-stage outcome, audit trail, and metrics for each.
#
# Usage:
#   1. In one terminal:  mvn -pl orchestrator spring-boot:run
#   2. In another:       ./scripts/demo.sh
#
# Artifacts for every run are written to runs/<runId>/.

set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:8081}"

if ! curl -fsS "$BASE_URL/api/runs" >/dev/null 2>&1; then
    echo "The orchestrator is not reachable at $BASE_URL." >&2
    echo "Start it first:  mvn -pl orchestrator spring-boot:run" >&2
    exit 1
fi

# start_run <scenarioTag> <featureRequest> -> prints the new run id
start_run() {
    local payload
    payload=$(printf '{"scenarioTag":"%s","featureRequest":"%s"}' "$1" "$2")
    curl -fsS -X POST "$BASE_URL/api/runs" -H 'Content-Type: application/json' -d "$payload" \
        | python3 -c "import sys,json; print(json.load(sys.stdin)['runId'])"
}

# decide <runId> <stage> <true|false> <approver> <comment> -> prints the resulting run status
decide() {
    local payload
    payload=$(printf '{"stage":"%s","approved":%s,"approver":"%s","comment":"%s"}' "$2" "$3" "$4" "$5")
    curl -fsS -X POST "$BASE_URL/api/runs/$1/approvals" -H 'Content-Type: application/json' -d "$payload" \
        | python3 -c "import sys,json; print('    run status ->', json.load(sys.stdin)['status'])"
}

report() {
    local run_id="$1"
    echo
    echo "  stages:"
    curl -fsS "$BASE_URL/api/runs/$run_id" | python3 -c '
import sys, json
for s in json.load(sys.stdin)["stages"]:
    stage, status, rev, attempts = s["stage"], s["status"], s["revision"], s["attemptCount"]
    print(f"    {stage:<18} {status:<22} rev={rev} attempts={attempts}")'
    echo "  audit trail:"
    curl -fsS "$BASE_URL/api/runs/$run_id/audit" | python3 -c '
import sys, json
for e in json.load(sys.stdin):
    event, stage = e["eventType"], e["stage"] or "-"
    message = (e["message"] or "")[:64]
    print(f"    {event:<22} {stage:<18} {message}")'
    echo "  metrics:"
    curl -fsS "$BASE_URL/api/runs/$run_id/metrics" | python3 -c '
import sys, json
m = json.load(sys.stdin)
keys = ("status", "stagesPassed", "totalAgentAttempts", "retryCount", "rollbackCount",
        "policyViolationCount", "approvalsGranted", "approvalsRejected", "autonomyRate",
        "totalDurationMs")
for key in keys:
    print(f"    {key:<22} {m[key]}")'
    echo "  artifacts: runs/$run_id/"
}

echo "=============================================================================="
echo " Scenario 1 (greenfield): a clear new-feature request, both approvals granted"
echo "=============================================================================="
RUN_1=$(start_run greenfield "Add an endpoint that lets a caller create a short link with their own custom alias, rejecting the request if that alias is already taken.")
echo "  run: $RUN_1"
decide "$RUN_1" ARCHITECTURE true staff-engineer "Design reuses the existing alias collision check."
decide "$RUN_1" IMPLEMENTATION true tech-lead "Additive, covered by tests."
report "$RUN_1"

echo
echo "=============================================================================="
echo " Scenario 2 (brownfield): extends existing analytics; the design is rejected"
echo " once, which rolls back and re-plans everything downstream of it"
echo "=============================================================================="
RUN_2=$(start_run brownfield "Marketing wants per-day click counts for each short link, fast enough to drive a dashboard.")
echo "  run: $RUN_2"
decide "$RUN_2" ARCHITECTURE false staff-engineer "Daily aggregation belongs behind AnalyticsService, not inline in UrlService."
decide "$RUN_2" ARCHITECTURE true staff-engineer "Revised design is scoped correctly."
decide "$RUN_2" IMPLEMENTATION true tech-lead "Additive change, rollback plan documented."
report "$RUN_2"

echo
echo "=============================================================================="
echo " Scenario 3 (ambiguous): an under-specified request the requirements agent has"
echo " to normalize and record explicit assumptions for"
echo "=============================================================================="
RUN_3=$(start_run ambiguous "Links should expire, somehow. Make it work sensibly.")
echo "  run: $RUN_3"
decide "$RUN_3" ARCHITECTURE true staff-engineer "Assumptions are reasonable; proceed."
decide "$RUN_3" IMPLEMENTATION true tech-lead "Approved."
report "$RUN_3"

echo
echo "=============================================================================="
echo " Pipeline-wide metrics"
echo "=============================================================================="
curl -fsS "$BASE_URL/api/runs/metrics/summary" | python3 -m json.tool
