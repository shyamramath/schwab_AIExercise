# How the orchestrator builds an application

## Validating it yourself

```bash
./scripts/validate.sh
```

43 assertions, roughly two minutes. It builds, runs all 77 tests, boots the service, drives four
runs through it, applies one run's produced code to the real `urlshortener` module, **compiles it
and runs the module's tests**, then reverts the change with git and confirms the tree is clean. It
exits non-zero if anything fails, so it is a check rather than a demonstration.

The part worth watching is section 4: the orchestrator writes actual `.java` files and the build
goes green against them.

## The path from a sentence to applied code

Six stages, two human approvals, and one explicit apply. Nothing moves unless the stage before it
passed its gate.

```
  feature request
        │
        ▼
  REQUIREMENTS ──── open questions? ──► BLOCKED_ON_CLARIFICATION
        │                                      │ POST /answers
        │ ◄────────────────────────────────────┘ (re-runs with the answers)
        ▼
  ARCHITECTURE ──────────────────────► BLOCKED_ON_APPROVAL
        │                                      │ POST /approvals
        │ ◄────────────────────────────────────┘
        ▼                              (rejection rolls back everything below)
  IMPLEMENTATION ────────────────────► BLOCKED_ON_APPROVAL
        │  emits ### FILE: blocks              │ POST /approvals
        │ ◄────────────────────────────────────┘
        ▼
   TEST ∥ DOCUMENTATION      (parallel; both keyed to the same implementation revision)
        │
        ▼
  RELEASE_READINESS ── GO/NO-GO ──► run PASSED
        │
        ▼
  POST /apply ──► files written into the repository
```

Step by step, against a running service:

```bash
# 1. State the request. The run stops before anything is designed if it is unclear.
RUN=$(curl -s -X POST localhost:8081/api/runs -H 'Content-Type: application/json' -d '{
  "scenarioTag": "greenfield",
  "featureRequest": "Links should expire, somehow. Make it work sensibly."
}' | python3 -c 'import sys,json; print(json.load(sys.stdin)["runId"])')

# 2. See what it needs to know. It asks rather than guessing.
curl -s "localhost:8081/api/runs/$RUN/questions?openOnly=true" | python3 -m json.tool
#   "question": "Should expiry be an absolute timestamp, or a TTL measured from creation?"
#   "whyItMatters": "An absolute timestamp is a column set at creation; a TTL is a policy
#                    applied at read time, and the two produce different stored state."

# 3. Answer. The requirements stage re-runs with your answers as settled requirements.
curl -s -X POST "localhost:8081/api/runs/$RUN/answers" -H 'Content-Type: application/json' -d '{
  "answeredBy": "product-owner",
  "answers": [{"questionId": 1, "answer": "TTL from creation, default 30 days."},
              {"questionId": 2, "answer": "410 Gone."},
              {"questionId": 3, "answer": "Retain rows so analytics still resolve."}]
}'

# 4. Review the design, then approve or reject it.
curl -s "localhost:8081/api/runs/$RUN/stages/ARCHITECTURE" | python3 -c 'import sys,json; print(json.load(sys.stdin)["output"])'
curl -s -X POST "localhost:8081/api/runs/$RUN/approvals" -H 'Content-Type: application/json' -d '{
  "stage": "ARCHITECTURE", "approved": true, "approver": "staff-engineer", "comment": "Scoped correctly."
}'

# 5. Review the actual code it wrote, then approve it.
curl -s "localhost:8081/api/runs/$RUN/stages/IMPLEMENTATION" | python3 -c 'import sys,json; print(json.load(sys.stdin)["output"])'
curl -s -X POST "localhost:8081/api/runs/$RUN/approvals" -H 'Content-Type: application/json' -d '{
  "stage": "IMPLEMENTATION", "approved": true, "approver": "tech-lead", "comment": "Additive."
}'
# -> tests and docs run in parallel, release readiness returns GO, run PASSED

# 6. Put the code in the repository. The run never does this for you.
curl -s -X POST "localhost:8081/api/runs/$RUN/apply" | python3 -m json.tool
#   {"fileCount": 2, "files": ["urlshortener/src/main/java/.../LinkStatusResponse.java",
#                              "urlshortener/src/test/java/.../LinkStatusResponseTest.java"]}

# 7. Everything that happened, and why.
curl -s "localhost:8081/api/runs/$RUN/audit" | python3 -m json.tool
```

## Pointing it at a genuinely new project

The engine holds no knowledge of the URL shortener. Re-targeting it is configuration plus markdown:

| To change | Edit |
| --- | --- |
| What system is being built | `resources/prompts/system-context.md` - architecture, conventions, constraints |
| Where code is written | `orchestrator.source-root`, `orchestrator.base-package-path` |
| What existing code a design is shown | `orchestrator.focus-files.<scenarioTag>` |
| What each stage is asked to do | `resources/prompts/<stage>.system.md` |
| What context each stage receives | `resources/prompts/<stage>.user.md` |
| Stages themselves | `StageType` + `DagDefinition` + two markdown files per new stage |

Nothing needs recompiling to re-target: set `orchestrator.prompt-dir` to a directory and the `.md`
files there override the shipped defaults.

For an empty project, point `source-root` at the new tree, describe the target in
`system-context.md`, and drive features through one run at a time. Each run is independently
gated, approved, audited, and applied, so the application accumulates as a sequence of reviewed
changes rather than one unreviewable dump.

## What is proven, and what is not

Being precise about this, because the distinction matters:

**Proven by `validate.sh`:**
- The orchestration is real - gates block, rejections roll back downstream work, questions hold the
  pipeline, approvals are revision-scoped, retries are bounded, the audit trail reconstructs the run.
- The output is real code, not prose about code: it writes `.java` files, they compile, and the
  generated tests pass against the actual module.
- State is durable - a run survives a restart and resumes from its persisted state.
- The applier refuses to write outside the configured roots, including via `../` traversal.

**Not proven, and currently cannot be here:**
- **The quality of what the agents write.** With no `ANTHROPIC_API_KEY` set, agents run on
  deterministic templates from `resources/templates/`. Those produce a real, compiling file - which
  is what makes the pipeline testable offline - but it is a *fixed* file, not a response to your
  request. Set an API key and the identical path runs against the real model; the orchestration
  does not change, only the content does.
- So: this repository demonstrates that the governance works. It does not demonstrate that an LLM
  writes good code, and no amount of orchestration would.

## Known gaps

- **No build verification inside the loop.** `validate.sh` compiles the code *after* applying it,
  but the implementation exit gate does not compile the proposed change before asking for human
  approval. A model that emits non-compiling code would reach the approver, who would have to catch
  it. This is the most valuable thing still missing: compiling and testing the change in a sandbox
  as an exit gate, feeding failures back into the existing retry budget.
- **No AI-DLC phase grouping.** The six stages map cleanly onto Inception
  (requirements, architecture), Construction (implementation, test, documentation), and Validation
  (release readiness), but nothing in the code expresses the phase boundary - which is where a
  checkpoint and a commit belong.
- **Run state is not committed to git.** It is durable in H2 and the artifacts are under
  `runs/<runId>/`, but there is no per-phase JSON snapshot committed as the portable, reviewable
  record.
- **Approvals are unauthenticated.** Any caller can approve as any name.
