# Agentic SDLC Orchestration System

An orchestration engine that drives a software change through the full SDLC lifecycle -
requirements → architecture → implementation → {test, documentation} → release readiness - as a
**governed dependency graph**, with LLM-backed agents doing the work at each stage and real
engineering controls between them: entry/exit gates, policy guardrails, human approval
checkpoints, retries, rollback and re-planning, an append-only audit trail, and metrics.

The system it reasons about is in this same repository: `urlshortener`, a working Java 21 /
Spring Boot 3 URL shortener with REST APIs, redirects, click analytics, caching, and rate
limiting. Brownfield runs feed that module's real source to the Architect Agent, so designs
reference classes and methods that actually exist rather than invented ones.

| Module | What it is |
| --- | --- |
| [`orchestrator/`](orchestrator) | The orchestration engine, agents, gates, policy, approvals, audit, metrics, REST API |
| [`urlshortener/`](urlshortener) | The target system the orchestrator plans changes against |

**Start here:**

| Document | What it covers |
| --- | --- |
| [docs/decisions.md](docs/decisions.md) | Every project decision, why it was made, and how to reverse it |
| [docs/architecture.md](docs/architecture.md) | Execution model, gate semantics, failure handling |
| [docs/greenfield-walkthrough.md](docs/greenfield-walkthrough.md) | Request → applied code, and how to re-target the engine |

Per-run decisions - the questions agents asked, the answers given, who approved what against which
content hash - are committed per run to `runs/<runId>/state/<phase>.json`.

## Quick start

Requires Java 21+ and Maven.

```bash
# build and run every test in both modules
mvn test

# start the orchestrator (serves on :8081, runs from the repo root)
mvn -pl orchestrator spring-boot:run

# in a second terminal: drive all three demo scenarios end to end
./scripts/demo.sh
```

No API key is needed. Without one, agents are backed by a deterministic template client, so the
entire pipeline - gates, approvals, retries, rollback, metrics - runs and is observable offline.
To use the real model instead:

```bash
export ANTHROPIC_API_KEY=sk-ant-...
mvn -pl orchestrator spring-boot:run
```

A failed API call degrades that single stage to deterministic output rather than failing the
run, and the audit trail records which path produced each stage's content.

The `urlshortener` service runs independently on `:8080` via `mvn -pl urlshortener spring-boot:run`.

## Walking through a run by hand

```bash
# 1. start a run - returns a runId and stops at the design approval gate
curl -s -X POST localhost:8081/api/runs -H 'Content-Type: application/json' -d '{
  "scenarioTag": "brownfield",
  "featureRequest": "Marketing wants per-day click counts for each short link, fast enough to drive a dashboard."
}' | python3 -m json.tool

# 2. see where it stopped and why
curl -s localhost:8081/api/runs/<runId> | python3 -m json.tool

# 3. read what the design agent actually produced
curl -s localhost:8081/api/runs/<runId>/stages/ARCHITECTURE | python3 -m json.tool

# 4. reject it - this rolls back the design and everything downstream of it
curl -s -X POST localhost:8081/api/runs/<runId>/approvals -H 'Content-Type: application/json' -d '{
  "stage": "ARCHITECTURE", "approved": false, "approver": "staff-engineer",
  "comment": "Daily aggregation belongs behind AnalyticsService, not inline in UrlService."
}' | python3 -m json.tool

# 5. approve the revised design, then the code change, and the run completes
curl -s -X POST localhost:8081/api/runs/<runId>/approvals -H 'Content-Type: application/json' -d '{
  "stage": "ARCHITECTURE", "approved": true, "approver": "staff-engineer", "comment": "Scoped correctly now."
}'
curl -s -X POST localhost:8081/api/runs/<runId>/approvals -H 'Content-Type: application/json' -d '{
  "stage": "IMPLEMENTATION", "approved": true, "approver": "tech-lead", "comment": "Additive, rollback plan documented."
}'

# 6. read the decision lineage and the metrics derived from it
curl -s localhost:8081/api/runs/<runId>/audit   | python3 -m json.tool
curl -s localhost:8081/api/runs/<runId>/metrics | python3 -m json.tool
```

Every stage's output is also written to `runs/<runId>/` as markdown - requirements, design,
proposed code change, tests, docs, and the release decision.

## API

| Method | Path | Purpose |
| --- | --- | --- |
| `POST` | `/api/runs` | Start a run (`scenarioTag`: `greenfield` \| `brownfield` \| `ambiguous`, `featureRequest`) |
| `GET` | `/api/runs` | List runs |
| `GET` | `/api/runs/{runId}` | Run state, stage statuses, pending approvals (`?includeOutput=true` for full artifacts) |
| `GET` | `/api/runs/{runId}/stages/{stage}` | One stage's status and full output |
| `POST` | `/api/runs/{runId}/approvals` | Record a human decision (`stage`, `approved`, `approver`, `comment`) |
| `POST` | `/api/runs/{runId}/advance` | Re-tick a run; no-op once settled |
| `GET` | `/api/runs/{runId}/report` | A readable account of the run, phase by phase (also written to `runs/<runId>/report.md`) |
| `GET` | `/api/runs/{runId}/checkpoint` | The committed state snapshot |
| `GET` | `/api/runs/{runId}/audit` | Append-only decision lineage |
| `GET` | `/api/runs/{runId}/metrics` | Per-run metrics |
| `GET` | `/api/runs/metrics/summary` | Pipeline-wide rollup |

## How the requirements map to the code

| Requirement | Where it lives |
| --- | --- |
| Multi-stage SDLC lifecycle | `core/StageType`, `core/DagDefinition` |
| Specialised agent per stage | `agent/` - Requirements, Architect, Implementation, Test, Documentation, ReleaseReadiness |
| Non-linear, dependency-driven execution | `core/OrchestrationEngine.advance()` - a reconciliation loop over persisted state |
| Parallel stages with a sync barrier | TEST ∥ DOCUMENTATION → RELEASE_READINESS, dispatched on `stageExecutor` |
| Entry/exit quality gates | `gate/EntryGate`, `gate/ExitGate`, defined per node in `DagDefinition` |
| Security / compliance / change-control guardrails | `gate/PolicyEngine` + `gate/rules/` (3 rules, severity-graded) |
| Human approval at high-impact points | `approval/ApprovalService`, revision-scoped in `approval/ApprovalEntity` |
| Retries with rollback to last good state | `retry/RollbackManager` + the per-node retry budget |
| Dynamic re-planning when upstream output changes | `replan/ReplanService` via `inputHashSnapshot` comparison |
| Audit-grade decision lineage | `audit/` - append-only, hash-stamped, causally linked |
| Observability | `metrics/MetricsService`, derived from the audit trail |
| Real LLM integration with graceful degradation | `llm/` - `ClaudeLlmClient` → `FallbackLlmClient` → `TemplateLlmClient`, degrading only on transient failures |
| Asking rather than assuming | `clarification/` - questions block their stage until answered |
| Engineering standards per stage | `skill/SkillLibrary` + `resources/skills/` |
| Generated code compiled and tested before review | `verify/BuildVerifier` |
| Produced files written into the repository | `workspace/ProposedChangeParser`, `workspace/ChangeApplier` |
| AI-DLC phases and committed state | `core/Phase`, `checkpoint/` |
| Prompts and standards as editable markdown | `prompt/PromptLibrary`, `resources/prompts/` |

## Tests

```bash
mvn test
```

57 tests. The orchestrator's cover the happy path, the parallel dispatch invariant, the audit
trail's ordering and content, rejection → rollback → re-plan, re-plan budget exhaustion,
in-stage retry after a gate rejection, a policy guardrail forcing review on a stage that
normally needs none, LLM fallback, the gate and policy rule semantics, and the REST surface
including its error responses, plus the brownfield context reader asserted against the real
`urlshortener` module on disk.

`llm/ScriptedLlmClient` (test scope) makes the failure paths deterministic by scripting what a
given agent role returns for its next N calls.

## Configuration

`orchestrator/src/main/resources/application.yml`:

| Key | Default | Meaning |
| --- | --- | --- |
| `orchestrator.workspace-root` | `runs` | Where each run's artifacts are written |
| `orchestrator.repo-root` | `.` | Repository root the Architect Agent reads real source from |
| `orchestrator.max-revisions` | `1` | Re-plans allowed per stage before the run aborts |
| `orchestrator.stage-threads` | `4` | Pool size for parallel stage dispatch |
| `orchestrator.write-artifacts` | `true` | Whether stage outputs are written to disk |
| `orchestrator.llm.api-key` | *(empty)* | Falls back to `ANTHROPIC_API_KEY`; empty means deterministic mode |
