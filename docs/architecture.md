# Agentic SDLC Orchestration System - Architecture

> **Note.** This describes the engine's design. For *why* each choice was made, what it cost, and
> how to reverse it, see [decisions.md](decisions.md). For the path from a request to applied code,
> see [greenfield-walkthrough.md](greenfield-walkthrough.md).

## What this is

An orchestration engine that drives a software change through the SDLC lifecycle -
requirements, architecture, implementation, test, documentation, release readiness - as a
**governed dependency graph** rather than a linear script. Each stage is handled by a
specialised agent backed by an LLM; between the agents sits the part that makes this an
engineering system rather than a prompt chain: entry/exit gates, policy guardrails, human
approval checkpoints, retries, rollback and re-planning, an append-only audit trail, and
metrics derived from that trail.

The target system it reasons about is the `urlshortener` module in this repository: a real
Java 21 / Spring Boot 3 service with controllers, services, repositories, caching, and rate
limiting. Brownfield runs feed real source files from that module to the Architect Agent, so
designs reference classes and methods that actually exist.

## The pipeline

```mermaid
flowchart TD
    subgraph INC["Inception — intent is clarified and a design is agreed"]
        REQ["REQUIREMENTS"]
        ARCH["ARCHITECTURE"]
    end
    subgraph CON["Construction — implemented, tested, documented"]
        IMPL["IMPLEMENTATION"]
        TEST["TEST"]
        DOC["DOCUMENTATION"]
    end
    subgraph VAL["Validation — evidence judged fit to release"]
        REL["RELEASE_READINESS"]
    end

    REQ --> ARCH
    ARCH --> IMPL
    IMPL --> TEST
    IMPL --> DOC
    TEST --> REL
    DOC --> REL

    G1(["human sign-off: design"]) -.-> ARCH
    G2(["human sign-off: code change"]) -.-> IMPL

    classDef gate fill:#fff3cd,stroke:#b8860b,color:#5c4400
    classDef stage fill:#e8f0fe,stroke:#3c6ea5,color:#14304d
    class G1,G2 gate
    class REQ,ARCH,IMPL,TEST,DOC,REL stage
```

TEST and DOCUMENTATION depend only on IMPLEMENTATION, so they are dispatched together.
RELEASE_READINESS is the synchronisation barrier: it waits for both.

Defined in `core/DagDefinition.java` as a list of `StageNode` records — dependencies, entry gate,
exit gate, whether human approval is required, and a retry budget. The engine reads this definition;
it has no hard-coded stage order, so re-shaping the pipeline means editing the definition, not the
scheduler.

## What a stage can do

Every stage moves through the same lifecycle, whatever work it performs.

```mermaid
stateDiagram-v2
    [*] --> PENDING
    PENDING --> RUNNING: dependencies met, entry gate passes
    PENDING --> FAILED: entry gate refuses dispatch

    RUNNING --> BLOCKED_ON_CLARIFICATION: agent raised questions
    BLOCKED_ON_CLARIFICATION --> PENDING: every question answered

    RUNNING --> BLOCKED_ON_APPROVAL: content valid, awaiting sign-off
    BLOCKED_ON_APPROVAL --> PASSED: approved
    BLOCKED_ON_APPROVAL --> ROLLED_BACK: rejected

    RUNNING --> PASSED: exit gate passes
    RUNNING --> RUNNING: retry, gate rejected the content
    RUNNING --> FAILED: retry budget exhausted

    FAILED --> ROLLED_BACK: revision budget remains
    ROLLED_BACK --> PENDING: re-planned at a new revision

    PASSED --> [*]
    FAILED --> [*]: budget spent, run aborts
```

A rollback applies to the stage *and its entire transitive downstream closure*, so rejecting a design
invalidates the code, tests, documentation and release decision in one move.

## Control flow

`advance()` is a reconciliation loop, not a call chain. Each tick reads persisted state and takes
whatever action that state implies.

```mermaid
flowchart TD
    T["tick"] --> TERM{"run already<br/>terminal?"}
    TERM -->|yes| RET["return"]
    TERM -->|no| CLR{"a blocked stage<br/>has all answers?"}
    CLR -->|yes| RESUME["re-queue it at the same revision"] --> T
    CLR -->|no| APV{"an approval<br/>decided?"}
    APV -->|granted| PASS["re-evaluate exit gate, mark PASSED"] --> T
    APV -->|rejected| RB["roll back, re-plan"] --> T
    APV -->|no| STALE{"a passed stage's<br/>inputs changed?"}
    STALE -->|yes| RB
    STALE -->|no| READY{"any stage PENDING<br/>with dependencies met?"}
    READY -->|no| SETTLE["settle: PASSED / BLOCKED / FAILED / ABORTED"]
    READY -->|yes| DISP["dispatch them, in parallel if independent"] --> T

    classDef decision fill:#fff3cd,stroke:#b8860b,color:#5c4400
    classDef action fill:#e8f0fe,stroke:#3c6ea5,color:#14304d
    class TERM,CLR,APV,STALE,READY decision
    class RESUME,PASS,RB,DISP,SETTLE,RET action
```

Because every tick is driven by persisted state rather than by where control happens to be, a run can
be resumed after a restart, advanced after an out-of-band change, or pushed *backwards* by a rollback
and still converge. `MAX_TICKS` bounds the loop; the revision budget bounds re-planning.

## Components

```mermaid
flowchart LR
    subgraph IF["Operator surface"]
        API["api<br/><i>RunController, ConfigController</i>"]
    end
    subgraph ENGINE["Orchestration"]
        CORE["core<br/><i>OrchestrationEngine, DagDefinition</i>"]
        GATE["gate<br/><i>entry/exit gates, PolicyEngine</i>"]
        RETRY["retry + replan<br/><i>RollbackManager, ReplanService</i>"]
    end
    subgraph HUMAN["Human in the loop"]
        APPR["approval"]
        CLARIF["clarification"]
    end
    subgraph WORK["Doing the work"]
        AGENT["agent<br/><i>PromptedAgent, AgentCatalog</i>"]
        PROMPT["prompt + skill<br/><i>markdown libraries</i>"]
        LLM["llm<br/><i>Claude, Fallback, Template</i>"]
    end
    subgraph OUT["Output and evidence"]
        WS["workspace<br/><i>ProposedChangeParser, ChangeApplier</i>"]
        VERIFY["verify<br/><i>BuildVerifier</i>"]
        CP["checkpoint + report"]
        AUDIT["audit + metrics"]
    end

    API --> CORE
    CORE --> GATE
    CORE --> RETRY
    CORE --> APPR
    CORE --> CLARIF
    CORE --> AGENT
    CORE --> VERIFY
    CORE --> WS
    CORE --> CP
    CORE --> AUDIT
    AGENT --> PROMPT
    AGENT --> LLM
    CP --> AUDIT
    VERIFY --> WS

    classDef box fill:#e8f0fe,stroke:#3c6ea5,color:#14304d
    class API,CORE,GATE,RETRY,APPR,CLARIF,AGENT,PROMPT,LLM,WS,VERIFY,CP,AUDIT box
```

Agent invocation is the only slow, parallel part and happens off the scheduling thread, returning a
pure value. All persistence and auditing happens back on the calling thread, so no JPA state is ever
shared across threads.

## Execution model

`core/OrchestrationEngine.advance(runId)` is a reconciliation loop, not a call chain. Each
tick reads the run's persisted state and takes whatever action that state implies:

1. **Apply a granted approval** - re-evaluate the stage's exit gate now that sign-off exists.
2. **Apply a rejection** - roll the stage back (see below).
3. **Re-plan stale stages** - `ReplanService` compares each passed stage's
   `inputHashSnapshot` against a fresh hash of its upstream outputs; a mismatch means the
   stage's inputs changed after it ran, so it is rolled back and re-queued.
4. **Dispatch ready stages** - every `PENDING` stage whose dependencies have all `PASSED`.
5. **Settle** - if nothing is dispatchable, the run becomes `PASSED`, `BLOCKED_ON_APPROVAL`,
   `FAILED`, or `ABORTED`.

Because each tick is driven by persisted state rather than by where control happens to be, a
run can be resumed, advanced after an out-of-band change, or pushed *backwards* by a rollback
and still converge. `MAX_TICKS` bounds the loop; the revision budget bounds re-planning.

### Parallelism

Stages dispatched in the same tick run on a bounded pool (`stage-threads`). The parallel task
calls the agent and evaluates gates against an immutable `RunView` snapshot and returns a pure
`StageAttemptOutcome`; **all persistence and auditing happens back on the scheduling thread**.
No JPA entity or repository is touched from a worker thread, which is what makes the
concurrency safe without locking. TEST and DOCUMENTATION both key off the same
`inputHashSnapshot`, proving they saw the same implementation revision.

## Gates

Two gates per stage, both pure functions of a `GateContext` (run snapshot, stage, approval
state, policy violations):

- **Entry gate** - refuses to dispatch the agent at all, e.g. ARCHITECTURE will not start
  until REQUIREMENTS has actually `PASSED`.
- **Exit gate** - decides whether output may be published as the stage's result. These are
  specific, not ceremonial: TEST rejects output containing no `@Test` methods;
  RELEASE_READINESS rejects a verdict that states neither GO nor NO-GO, and refuses to pass
  while any high-severity policy violation is still open.

The engine evaluates each exit gate **twice** to separate two different failures:

| Evaluation | Meaning when it fails |
| --- | --- |
| with `approvalGranted = true` | the content itself is wrong → **retry the agent** |
| with the real approval state | content is fine, a human has not signed off → **block** |

Without that split, a stage awaiting sign-off would look identical to a stage producing
garbage, and the engine would burn its retry budget re-running an agent whose output was
already acceptable.

## Policy guardrails

`gate/PolicyEngine` runs every `PolicyRule` against a stage's output and returns violations
with a severity. A **HIGH** severity violation forces the stage to `BLOCKED_ON_APPROVAL` even
if the stage would not otherwise need sign-off - the system never silently releases past a
tripped guardrail.

| Rule | Severity | Guards against |
| --- | --- | --- |
| `no-secrets-in-output` | HIGH | credentials, AWS keys, or private keys embedded in any stage's output |
| `no-destructive-schema-change-without-approval` | HIGH | `DROP TABLE` / `DROP COLUMN` / `TRUNCATE` reaching a merge without explicit human sign-off |
| `dependency-allowlist` | MEDIUM | supply-chain risk: a new Maven dependency outside the approved group prefixes |

RELEASE_READINESS additionally sees every violation still open *elsewhere* in the run, so a
guardrail tripped upstream cannot be released past - unless a human explicitly approved that
stage, which is what accepting the risk means here.

## Human-in-the-loop

Approval is required at exactly the two points where an agent's output has real-world
consequence: **the design** (before implementation effort is spent on it) and **the code
change** (before it could be merged). Everything else runs unattended unless a policy
guardrail escalates it.

Approvals are scoped to `(run, stage, revision)` - `approval/ApprovalEntity` stores the
revision and the output hash that was signed off. If a stage is rolled back and re-planned,
its revision increments and the previous approval no longer applies, so the *new* content must
be approved on its own merits. This is the detail that stops "approved once, approved forever"
from quietly becoming a rubber stamp over changed content.

## Failure handling: retry, rollback, re-plan

Three distinct mechanisms, in escalating order:

1. **Retry** (in-stage) - the exit gate rejected the content; the agent is re-invoked, up to
   the node's `maxRetries`. Same revision, `attemptCount` increments.
2. **Rollback and re-plan** - retries are exhausted, or a human rejected the output.
   `RollbackManager` marks the stage and its entire transitive downstream closure
   `ROLLED_BACK`, then resets them to `PENDING` with an incremented `revision`. Discarded
   output is cleared, so nothing downstream can keep consuming it.
3. **Abort** - the revision budget (`orchestrator.max-revisions`) is spent. The run ends
   `ABORTED` rather than looping, with the reason in the audit trail.

A rejection of ARCHITECTURE therefore invalidates the design, the code change, the tests, the
docs, and the release decision in one move - and the re-run produces a fresh design needing a
fresh approval.

## Audit trail

`audit/AuditEventEntity` is append-only and every state transition writes to it:
`RUN_STARTED`, `LLM_MODE_SELECTED`, `STAGE_STARTED`, `STAGE_COMPLETED`, `STAGE_FAILED`,
`STAGE_RETRIED`, `POLICY_VIOLATION`, `APPROVAL_REQUESTED/GRANTED/REJECTED`,
`STAGE_ROLLED_BACK`, `STAGE_REPLANNED`, `RUN_COMPLETED`, `RUN_ABORTED`. Stage completions
record the content hash they passed with, approvals record the hash the approver signed, and
`causedByEventId` links an event to the decision that produced it. Reading
`GET /api/runs/{id}/audit` top to bottom reconstructs exactly what happened and why.

## Metrics

`metrics/MetricsService` derives every number from persisted state and the audit trail rather
than from a parallel counter set, so metrics cannot drift from the events they describe.

`autonomyRate` is the share of a run's stages that passed on the first attempt, at their
original revision, with no human decision recorded. It is counted **per stage, not per event**
on purpose: one rejection cascades into a rollback of every downstream stage, and charging
each of those separately would report a single human intervention as five.

## LLM integration

`LlmClientFactory` picks the backing at startup:

- **API key configured** → `ClaudeLlmClient` (Anthropic Messages API) wrapped in
  `FallbackLlmClient`. A failed call degrades that one stage to deterministic output instead
  of failing the run, and `mode()` records which path actually produced the content.
- **No key** → `TemplateLlmClient`, a deterministic client that keys its response on the
  `AGENT_ROLE` tag `AbstractAgent` prefixes onto every system prompt and splices in the
  scenario and feature request.

The fallback is not only a convenience for running offline: it keeps the orchestration
behaviour - gates, approvals, retries, rollback, metrics - fully exercisable and
deterministically testable, which is what the test suite relies on.

## Trade-offs and limits

- **Agents propose, they do not apply.** The Implementation Agent emits a proposed change as
  markdown with code blocks; nothing writes to the `urlshortener` source tree. For a system
  whose whole point is governance, applying unreviewed machine-written changes to a real
  codebase is the one thing it should not do. Artifacts land in `runs/<runId>/` for review.
- **Policy rules are textual.** Regex over agent output is cheap and legible but imprecise -
  `no-destructive-schema-change` deliberately errs toward flagging, including on prose that
  merely mentions `DROP TABLE`. The cost is an extra human review; the cost of the opposite
  error is an unreviewed destructive migration. Parsing real migration files is the production
  answer.
- **In-memory H2.** Runs do not survive a restart. The schema is ordinary JPA, so pointing at
  a real datasource is a configuration change, not a code change.
- **Single-process scheduling.** `advance()` runs in the caller's thread and the pipeline is
  in-process. Multi-instance deployment would need the tick to take a per-run lock; the state
  machine itself is already persistence-driven and would not need to change.
- **Approval is unauthenticated.** Any caller can approve as any name. Real deployment needs
  the approver bound to an authenticated identity, which is an authn/authz concern layered
  over the existing `ApprovalEntity` record.
