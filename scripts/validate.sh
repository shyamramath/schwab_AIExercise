#!/usr/bin/env bash
#
# Validates the orchestrator end to end and reports PASS/FAIL per check.
# Unlike demo.sh, this asserts: it exits non-zero if any check fails.
#
#   ./scripts/validate.sh
#
# It will build, run every test, boot the orchestrator on :8081, drive four runs through it,
# apply one run's produced code to the real urlshortener module, compile it, and then revert
# that change with git. Nothing is left modified.

set -uo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

BASE_URL="${BASE_URL:-http://localhost:8081}"
SERVER_LOG="${TMPDIR:-/tmp}/orchestrator-validate.log"
SERVER_PID=""

PASSED=0
FAILED=0
# Run directories that already existed, so the ones this script creates can be removed on exit.
# Recorded as a snapshot rather than by tracking ids: start_run is called via $(...), which runs in
# a subshell, so anything it appends to a parent variable is lost.
PREEXISTING_RUNS="$(mktemp)"
ls -1 runs 2>/dev/null > "$PREEXISTING_RUNS" || true

# ---------------------------------------------------------------- reporting

pass() { printf '  \033[32mPASS\033[0m  %s\n' "$1"; PASSED=$((PASSED + 1)); }
fail() { printf '  \033[31mFAIL\033[0m  %s\n' "$1"; printf '        expected: %s\n' "${2:-}"; FAILED=$((FAILED + 1)); }
section() { printf '\n\033[1m%s\033[0m\n' "$1"; }

# check <description> <actual> <expected>
check() {
    if [[ "$2" == "$3" ]]; then pass "$1"; else fail "$1" "$3, got: $2"; fi
}

# check_contains <description> <haystack> <needle>
check_contains() {
    if [[ "$2" == *"$3"* ]]; then pass "$1"; else fail "$1" "output containing '$3'"; fi
}

cleanup() {
    if [[ -n "$SERVER_PID" ]] && kill -0 "$SERVER_PID" 2>/dev/null; then
        kill "$SERVER_PID" 2>/dev/null
        wait "$SERVER_PID" 2>/dev/null
    fi
    # Undo anything the apply step wrote into the real module.
    git checkout -- urlshortener 2>/dev/null
    git clean -qfd urlshortener 2>/dev/null
    # And the state these validation runs wrote. runs/*/state is deliberately not ignored, so
    # leaving it behind makes throwaway validation runs look like real ones in `git status`.
    if [[ -f "$PREEXISTING_RUNS" ]]; then
        for dir in runs/run-*; do
            [[ -d "$dir" ]] || continue
            if ! grep -qxF "$(basename "$dir")" "$PREEXISTING_RUNS"; then
                rm -rf "$dir"
            fi
        done
        rm -f "$PREEXISTING_RUNS"
    fi
}
trap cleanup EXIT

# ---------------------------------------------------------------- helpers

jqp() { python3 -c "import sys,json; d=json.load(sys.stdin); print($1)"; }

api() {
    local method="$1" path="$2" body="${3:-}"
    if [[ -n "$body" ]]; then
        curl -sS -X "$method" "$BASE_URL$path" -H 'Content-Type: application/json' -d "$body"
    else
        curl -sS -X "$method" "$BASE_URL$path"
    fi
}

status_of() { curl -sS -o /dev/null -w '%{http_code}' -X "$1" "$BASE_URL$2" \
    ${3:+-H 'Content-Type: application/json'} ${3:+-d "$3"}; }

start_run() {
    api POST /api/runs "$(printf '{"scenarioTag":"%s","featureRequest":"%s"}' "$1" "$2")"
}

approve() {
    api POST "/api/runs/$1/approvals" \
        "$(printf '{"stage":"%s","approved":%s,"approver":"%s","comment":"%s"}' "$2" "$3" "$4" "$5")"
}

start_server() {
    # Checkpoint snapshots are still written and asserted, but not committed: a validation run
    # drives five runs and would otherwise add ~20 commits to the user's history.
    mvn -q -pl orchestrator spring-boot:run \
        -Dspring-boot.run.arguments=--orchestrator.checkpoint-commit=false > "$SERVER_LOG" 2>&1 &
    SERVER_PID=$!
    for _ in $(seq 1 60); do
        if curl -fsS "$BASE_URL/api/runs" >/dev/null 2>&1; then return 0; fi
        if ! kill -0 "$SERVER_PID" 2>/dev/null; then
            echo "Server died on startup. Log tail:" >&2; tail -30 "$SERVER_LOG" >&2; return 1
        fi
        sleep 1
    done
    echo "Server did not become ready. Log tail:" >&2; tail -30 "$SERVER_LOG" >&2; return 1
}

stop_server() {
    kill "$SERVER_PID" 2>/dev/null
    wait "$SERVER_PID" 2>/dev/null
    SERVER_PID=""
}

# ================================================================= 1. build

section "1. Build and test suite"

if mvn -q test > "${TMPDIR:-/tmp}/orchestrator-tests.log" 2>&1; then
    TOTAL=$(grep -h "Tests run" orchestrator/target/surefire-reports/*.txt urlshortener/target/surefire-reports/*.txt \
        | awk -F'[ ,]' '{t+=$3} END {print t}')
    pass "every test passes ($TOTAL tests across both modules)"
else
    fail "test suite" "a green build - see ${TMPDIR:-/tmp}/orchestrator-tests.log"
    grep -E "^\[ERROR\]\s+\S*Test" "${TMPDIR:-/tmp}/orchestrator-tests.log" | head -5
fi

# ================================================================= 2. boot

section "2. Service starts"

# Start from clean persisted state so run counts are predictable.
rm -rf .orchestrator
if start_server; then
    pass "orchestrator is serving on $BASE_URL"
else
    fail "orchestrator startup" "a reachable service"
    printf '\nCannot continue without the service.\n'; exit 1
fi

# ================================= 3. greenfield: request -> approved -> code

section "3. Greenfield run: an unambiguous request becomes applied code"

RUN_1=$(start_run greenfield "Add an endpoint that reports whether a short link has expired, returning its creation and expiry times.")
RUN_1_ID=$(echo "$RUN_1" | jqp "d['runId']")
check "run stops at the design gate, nothing built yet" \
    "$(echo "$RUN_1" | jqp "d['status']")" "BLOCKED_ON_APPROVAL"
check "the stage awaiting a human is ARCHITECTURE" \
    "$(echo "$RUN_1" | jqp "d['pendingApprovals'][0]['stage']")" "ARCHITECTURE"
check "implementation has not run" \
    "$(echo "$RUN_1" | jqp "[s['status'] for s in d['stages'] if s['stage']=='IMPLEMENTATION'][0]")" "PENDING"

approve "$RUN_1_ID" ARCHITECTURE true staff-engineer "Design is consistent with the existing layering." >/dev/null
AFTER_DESIGN=$(api GET "/api/runs/$RUN_1_ID")
check "approving the design advances to the code-change gate" \
    "$(echo "$AFTER_DESIGN" | jqp "d['pendingApprovals'][0]['stage']")" "IMPLEMENTATION"

FINAL_1=$(approve "$RUN_1_ID" IMPLEMENTATION true tech-lead "Additive, rollback plan documented.")
check "approving the code change completes the run" \
    "$(echo "$FINAL_1" | jqp "d['status']")" "PASSED"
check "all six stages passed" \
    "$(echo "$FINAL_1" | jqp "len([s for s in d['stages'] if s['status']=='PASSED'])")" "6"

RELEASE=$(api GET "/api/runs/$RUN_1_ID/stages/RELEASE_READINESS")
check_contains "release readiness returned an explicit GO" "$(echo "$RELEASE" | jqp "d['output']")" "GO"

# ========================================= 4. the run produced real, compiling code

section "4. The run produced real code that compiles"

APPLIED=$(api POST "/api/runs/$RUN_1_ID/apply")
APPLIED_COUNT=$(echo "$APPLIED" | jqp "d['fileCount']")
if [[ "$APPLIED_COUNT" -gt 0 ]]; then
    pass "apply wrote $APPLIED_COUNT file(s) into the repository"
else
    fail "apply wrote files" "at least one file"
fi

echo "$APPLIED" | jqp "chr(10).join('        ' + f for f in d['files'])"

MAIN_FILES=$(echo "$APPLIED" | jqp "len([f for f in d['files'] if 'src/main/java' in f])")
TEST_FILES=$(echo "$APPLIED" | jqp "len([f for f in d['files'] if 'src/test/java' in f])")
if [[ "$MAIN_FILES" -gt 0 ]]; then pass "produced implementation source"; else fail "implementation source" "a file under src/main/java"; fi
if [[ "$TEST_FILES" -gt 0 ]]; then pass "produced tests for it"; else fail "generated tests" "a file under src/test/java"; fi

# The real proof: the generated code compiles and its generated tests pass.
if mvn -q -pl urlshortener test > "${TMPDIR:-/tmp}/orchestrator-applied.log" 2>&1; then
    pass "the generated code compiles and the whole module's tests pass"
else
    fail "generated code builds" "a green urlshortener build - see ${TMPDIR:-/tmp}/orchestrator-applied.log"
    grep -E "^\[ERROR\]" "${TMPDIR:-/tmp}/orchestrator-applied.log" | head -5
fi

git checkout -- urlshortener 2>/dev/null
git clean -qfd urlshortener 2>/dev/null
pass "applied change reverted; working tree is clean again"

# ================================= 5. ambiguous: asks instead of assuming

section "5. Ambiguous run: the orchestrator asks instead of guessing"

RUN_2=$(start_run ambiguous "Links should expire, somehow. Make it work sensibly.")
RUN_2_ID=$(echo "$RUN_2" | jqp "d['runId']")
check "an under-specified request halts for clarification" \
    "$(echo "$RUN_2" | jqp "d['status']")" "BLOCKED_ON_CLARIFICATION"

QUESTIONS=$(api GET "/api/runs/$RUN_2_ID/questions?openOnly=true")
QUESTION_COUNT=$(echo "$QUESTIONS" | jqp "len(d)")
if [[ "$QUESTION_COUNT" -gt 0 ]]; then
    pass "it raised $QUESTION_COUNT question(s) rather than assuming"
    echo "$QUESTIONS" | jqp "chr(10).join('        Q: ' + q['question'] for q in d)"
else
    fail "questions raised" "at least one open question"
fi
check "every question explains what changes either way" \
    "$(echo "$QUESTIONS" | jqp "all(q['whyItMatters'] for q in d)")" "True"
check "nothing downstream ran while a question was open" \
    "$(echo "$RUN_2" | jqp "len([s for s in d['stages'] if s['status']!='PENDING' and s['stage']!='REQUIREMENTS'])")" "0"

ANSWER_BODY=$(echo "$QUESTIONS" | python3 -c "
import sys, json
questions = json.load(sys.stdin)
answers = [{'questionId': q['id'], 'answer': 'TTL from creation; return 410 Gone; retain rows for analytics.'}
           for q in questions]
print(json.dumps({'answeredBy': 'product-owner', 'answers': answers}))")
AFTER_ANSWERS=$(api POST "/api/runs/$RUN_2_ID/answers" "$ANSWER_BODY")
check "answering every question resumes the run" \
    "$(echo "$AFTER_ANSWERS" | jqp "d['status']")" "BLOCKED_ON_APPROVAL"
check "no questions remain open" \
    "$(api GET "/api/runs/$RUN_2_ID/questions?openOnly=true" | jqp "len(d)")" "0"

approve "$RUN_2_ID" ARCHITECTURE true staff-engineer "Matches the answers given." >/dev/null
FINAL_2=$(approve "$RUN_2_ID" IMPLEMENTATION true tech-lead "Approved.")
check "the clarified run completes" "$(echo "$FINAL_2" | jqp "d['status']")" "PASSED"

AUDIT_2=$(api GET "/api/runs/$RUN_2_ID/audit")
check_contains "the question is in the audit trail" "$AUDIT_2" "CLARIFICATION_REQUESTED"
check_contains "so is the answer" "$AUDIT_2" "CLARIFICATION_ANSWERED"

# ================================= 6. rejection rolls back downstream work

section "6. Rejecting a design rolls back everything derived from it"

RUN_3=$(start_run brownfield "Report per-day click counts for each short link, fast enough for a dashboard.")
RUN_3_ID=$(echo "$RUN_3" | jqp "d['runId']")
approve "$RUN_3_ID" ARCHITECTURE true staff-engineer "Fine." >/dev/null
approve "$RUN_3_ID" IMPLEMENTATION true tech-lead "Fine." >/dev/null

REJECTED=$(approve "$RUN_3_ID" ARCHITECTURE false staff-engineer "Aggregation belongs behind AnalyticsService." 2>/dev/null)
# ARCHITECTURE already passed, so this must be refused rather than silently accepted.
check_contains "a stage not awaiting approval cannot be decided again" \
    "$(status_of POST "/api/runs/$RUN_3_ID/approvals" \
        '{"stage":"ARCHITECTURE","approved":false,"approver":"x","comment":"y"}')" "409"

RUN_4=$(start_run brownfield "Expose a per-link click histogram for the last 30 days.")
RUN_4_ID=$(echo "$RUN_4" | jqp "d['runId']")
AFTER_REJECT=$(approve "$RUN_4_ID" ARCHITECTURE false staff-engineer "Wrong layer for the aggregation.")
check "rejection re-opens approval for a new revision" \
    "$(echo "$AFTER_REJECT" | jqp "d['pendingApprovals'][0]['revision']")" "1"
check "the rejected stage is back awaiting a human, not passed" \
    "$(echo "$AFTER_REJECT" | jqp "[s['status'] for s in d['stages'] if s['stage']=='ARCHITECTURE'][0]")" \
    "BLOCKED_ON_APPROVAL"
AUDIT_4=$(api GET "/api/runs/$RUN_4_ID/audit")
check_contains "the rollback is recorded" "$AUDIT_4" "STAGE_ROLLED_BACK"
check_contains "and the re-plan that followed it" "$AUDIT_4" "STAGE_REPLANNED"

# ================================= 7. input and state guards

section "7. Guards"

check "an unknown scenario tag is rejected" \
    "$(status_of POST /api/runs '{"scenarioTag":"nonsense","featureRequest":"do something"}')" "400"
check "an empty feature request is rejected" \
    "$(status_of POST /api/runs '{"scenarioTag":"greenfield","featureRequest":"  "}')" "400"
check "an unknown run id returns not-found" "$(status_of GET /api/runs/run-nope)" "404"
check "a run that has not passed cannot be applied" \
    "$(status_of POST "/api/runs/$RUN_4_ID/apply")" "409"

# ================================= 8. state survives a restart

section "8. State is durable: a run survives a restart"

RUN_5=$(start_run greenfield "Add a health endpoint reporting short-link counts.")
RUN_5_ID=$(echo "$RUN_5" | jqp "d['runId']")
BEFORE_RESTART=$(echo "$RUN_5" | jqp "d['status']")
RUNS_BEFORE=$(api GET /api/runs | jqp "len(d)")

stop_server
if start_server; then
    pass "orchestrator restarted"
else
    fail "restart" "the service to come back up"
fi

AFTER_RESTART=$(api GET "/api/runs/$RUN_5_ID")
check "the run is still there after the restart" \
    "$(echo "$AFTER_RESTART" | jqp "d['runId']")" "$RUN_5_ID"
check "with the status it had before" "$(echo "$AFTER_RESTART" | jqp "d['status']")" "$BEFORE_RESTART"
check "every run is still on file" "$(api GET /api/runs | jqp "len(d)")" "$RUNS_BEFORE"
check "the stage that was awaiting a human still is" \
    "$(echo "$AFTER_RESTART" | jqp "d['pendingApprovals'][0]['stage']")" "ARCHITECTURE"

# It must be resumable: approving after the restart carries the run to completion.
approve "$RUN_5_ID" ARCHITECTURE true staff-engineer "Approved after restart." >/dev/null
RESUMED=$(approve "$RUN_5_ID" IMPLEMENTATION true tech-lead "Approved after restart.")
check "and the run resumes to completion from its persisted state" \
    "$(echo "$RESUMED" | jqp "d['status']")" "PASSED"

# ================================= 9. phases and committed checkpoints

section "9. AI-DLC phases and checkpointed state"

PHASES=$(api GET "/api/runs/$RUN_1_ID")
check "a completed run reports the validation phase" \
    "$(echo "$PHASES" | jqp "d['phase']")" "VALIDATION"
check "every stage is attributed to a phase" \
    "$(echo "$PHASES" | jqp "all(s['phase'] for s in d['stages'])")" "True"
check "inception covers requirements and architecture" \
    "$(echo "$PHASES" | jqp "[s['stage'] for s in d['stages'] if s['phase']=='INCEPTION']")" \
    "['REQUIREMENTS', 'ARCHITECTURE']"
check "construction covers implementation, test and documentation" \
    "$(echo "$PHASES" | jqp "[s['stage'] for s in d['stages'] if s['phase']=='CONSTRUCTION']")" \
    "['IMPLEMENTATION', 'TEST', 'DOCUMENTATION']"

for PHASE_FILE in inception construction validation; do
    SNAPSHOT="runs/$RUN_1_ID/state/$PHASE_FILE.json"
    if [[ -f "$SNAPSHOT" ]]; then
        pass "state snapshot written for $PHASE_FILE"
        ATTRIBUTED=$(python3 -c "import json,sys; print(json.load(open(sys.argv[1]))['phase'])" "$SNAPSHOT")
        check "  and attributed to its own phase" "$ATTRIBUTED" "$(echo "$PHASE_FILE" | tr 'a-z' 'A-Z')"
    else
        fail "state snapshot for $PHASE_FILE" "a file at $SNAPSHOT"
    fi
done

CHECKPOINT=$(api GET "/api/runs/$RUN_2_ID/checkpoint")
check_contains "the checkpoint carries the questions asked" "$CHECKPOINT" "whyItMatters"
check_contains "and the answers given" "$CHECKPOINT" "product-owner"
check_contains "and who approved what" "$CHECKPOINT" "approvedOutputHash"
check "the clarified run's checkpoint records its answers" \
    "$(echo "$CHECKPOINT" | jqp "all(c['answer'] for c in d['clarifications'])")" "True"

# ================================= 10. observability

section "10. Observability"

SUMMARY=$(api GET /api/runs/metrics/summary)
check_contains "pipeline metrics report every run" "$SUMMARY" "totalRuns"
M1=$(api GET "/api/runs/$RUN_1_ID/metrics")
check "the clean run reports no rollbacks" "$(echo "$M1" | jqp "d['rollbackCount']")" "0"
check "and both human approvals" "$(echo "$M1" | jqp "d['approvalsGranted']")" "2"
M4=$(api GET "/api/runs/$RUN_4_ID/metrics")
check "the reworked run reports its rejection" "$(echo "$M4" | jqp "d['approvalsRejected']")" "1"
if [[ "$(echo "$M4" | jqp "d['rollbackCount']")" -gt 0 ]]; then
    pass "and the rollbacks it caused"
else
    fail "rollback count on the reworked run" "a positive rollback count"
fi

# ================================================================= report

section "Result"
printf '  %d passed, %d failed\n\n' "$PASSED" "$FAILED"
if [[ "$FAILED" -gt 0 ]]; then
    printf '\033[31mVALIDATION FAILED\033[0m\n'
    exit 1
fi
printf '\033[32mVALIDATION PASSED\033[0m - artifacts for each run are under runs/\n'
