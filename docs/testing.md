# Testing approach, limitations and trade-offs

## How this is tested

Three layers, each answering a different question.

### 1. Unit and integration tests — 129 in the orchestrator

```bash
mvn test
```

Run against the deterministic template client, so the whole pipeline is exercisable offline and
repeatably. The template is not a mock bolted on for tests: it is a real `LlmClient` that keys its
response on the calling stage and is also the production degradation path for a transient API
failure. One implementation, two purposes.

What is covered, and why each earns its place:

| Area | What it pins |
| --- | --- |
| `OrchestrationEngineTest` | Happy path, the parallel-dispatch invariant (TEST and DOCUMENTATION key off the same `inputHashSnapshot`), audit ordering, rejection → rollback → re-plan, revision budget exhaustion |
| `OrchestrationEngineResilienceTest` | Retry after a gate rejection, permanent failure, abort, a HIGH-severity policy violation forcing review on a stage that needs none |
| `ClarificationLoopTest` | Questions block their stage, nothing downstream runs, answers reach later stages, partial answers keep it blocked, an answered question cannot block twice |
| `DagDefinitionTest` | The graph is acyclic, phases cover every stage once, each exit gate rejects what it should |
| `PolicyEngineTest` | Each rule, including that schema and dependency rules apply only to implementation |
| `ChangeApplierTest` | Refuses an unapproved run, and refuses paths escaping the source roots — including via `../` |
| `BuildVerifierTest` | Real builds against a tiny project: pass, fail, timeout, unrunnable tool, and that the source project is byte-identical afterwards |
| `CheckpointServiceTest` | Each phase file is attributed to the phase that completed, and carries questions, approvals and hashes |
| `RunReportServiceTest` | A run remains reportable once its database rows are gone |
| `ExistingTestVisibilityTest` | The test stage can see the tests it must repair |
| `TargetConfigurationTest` | The configured roots resolve — guarded by assumptions so an empty target skips rather than fails |
| `EmptyTargetTest` | Runs work against a bare skeleton, which is what lets the engine build a system from nothing |

`ScriptedLlmClient` (test scope) makes failure paths deterministic by scripting what a given stage
returns for its next N calls.

### 2. End-to-end validation — 57 assertions

```bash
./scripts/validate.sh        # no API key required
```

Builds, runs every test, boots the service, drives four runs, **applies generated code to the real
module, compiles it, runs its tests**, reverts, and cleans up after itself. Exits non-zero on any
failure. This is a check, not a demonstration: every line asserts.

Section 4 is the one that matters — the orchestrator's output compiling and passing against the real
project is the claim everything else supports.

### 3. The generated application's own tests — 24

```bash
mvn -pl urlshortener test
```

Written by the TEST stage, verified by a real build before a human saw them, and green against the
applied code. Plus a manual HTTP exercise on each run: create, redirect, unknown code, invalid URL.

### What each layer cannot tell you

Unit tests prove the governance behaves. `validate.sh` proves the pipeline produces compiling code.
Neither proves an LLM writes *good* code — see the limitation below, which is the important one.

---

## Limitations

### The one that matters

**Structural conformance is not correctness.** Run 1's generated code scored 14/14 on a structural
check of the Spring Boot and coding standards — constructor injection, transaction placement, records
for DTOs, `ProblemDetail` errors, validation as annotations — *while containing a transaction bug that
would have misbehaved in production*. It caught `DataIntegrityViolationException` and retried inside
the same `@Transactional` method, where Spring has already marked the transaction rollback-only.

It compiled. It would have passed its own unit tests, because the retry is tested with a **mocked**
repository where no transaction exists. It would have failed only under a roughly 1-in-3.5-trillion
code collision.

No automated gate in this system could have caught it. A human reading the diff did. That gap is the
argument for keeping human review, and it is why the skills say **Enforced** only where a gate or
policy rule genuinely checks the rule.

### Sample size

**One completed run produced shipping code.** Of five planned capabilities, one shipped; of five runs,
two passed, three aborted. That is not enough to say much about LLM code quality at scale. Runs 3–5
were meant to be that evidence and did not happen — the API credit balance ran out.

### Verification measures the harness as easily as the change

Three times a verification failure was about the harness rather than the code, and each cost a run:

1. The sandbox ran `mvn test` across the whole reactor, so this repository's own 115 tests ran on every
   attempt. Four of six attempts died as "did not finish within 300s".
2. The implementation stage ran `test-compile`, compiling the previous run's tests against signatures
   the approved design had deliberately changed — a deadlock by construction.
3. The test stage was given compiler errors about files it had never been shown.

All three are fixed and pinned. The deeper problem is unfixed: **a non-diagnostic verification failure
still consumes a retry.** The LLM client already distinguishes transient from permanent failures;
verification should make the same distinction between "the change is wrong" and "I could not judge
it".

### A stage can reduce coverage undetected

Run `run-eef8cfdd` repaired `ShortenerPropertiesTest` for a changed constructor and replaced five
tests with one, dropping every validation test for the configuration record. It passed every gate and
was applied.

The TEST exit gate checks `@Test` methods exist; build verification checks the suite passes. Neither
compares a repaired file against what it replaced, and fewer tests still pass. The prompt forbids
deleting a test to make the build pass — but **an instruction is not a control**, which is exactly why
the skills mark only genuinely checked rules as **Enforced**.

Recorded rather than fixed, deliberately: see decision 24. Until it is enforced, review the test files
a run repaired rather than the passing count.

### Other gaps, recorded not hidden

| Gap | Consequence |
| --- | --- |
| Approvals are unauthenticated | Any caller can approve as any name. Needs the approver bound to an authenticated identity — layered over the existing `ApprovalEntity`, which already records who and against which hash |
| `advance()` is synchronous | A human action blocks for minutes; HTTP calls time out and must be polled around |
| A human cannot raise a requirement mid-run | Only agents raise questions. A reviewer's new constraint has to be appended to an answer, as happened with the key-expiry requirement in the brownfield run |
| Policy rules are textual regex | `no-destructive-schema-change` fires on prose merely mentioning `DROP TABLE`. Deliberately errs toward flagging; parsing migration files is the production answer |
| Verification copies the whole repository per attempt | Fine at this size, wasteful at a large one. A worktree or overlay would be better |
| Retry × revision allows 6 generations per stage | Expensive when something is genuinely wrong. Sized when failures were assumed informative |
| In-memory H2 for the target | Generated data does not survive a restart. Configuration, not code |
| `ShortLinkService` builds the short URL and returns a DTO | Presentation concern in the service layer — noted at the gate, accepted, not yet fixed |

---

## Trade-offs taken

Each of these was a real fork, recorded with its reasoning in `docs/decisions.md`.

**Agents propose; a separate call applies.** A completed run writes nothing. For a system whose
purpose is governance, auto-applying machine-written code is the one thing it must not do. The cost
is a manual step; the benefit is that applying is a deliberate act with its own audit event.

**Only `pom.xml` and `application.yml` are seeded.** The alternative — letting agents write build
files and configuration — was rejected because it widens the write surface that stops an agent
writing anywhere interesting. The cost is that the orchestrator cannot bootstrap a project from
literally nothing.

**Approvals are revision-scoped.** An approval records the revision and the content hash it was given
against, so a rolled-back stage must be approved again. The cost is a second review round after any
rejection; the benefit is that "approved once" never silently becomes approval of rewritten content.

**Fallback only on transient failures.** A 429 or 5xx degrades to templated output; every other 4xx
propagates and fails the run. The cost is that a misconfiguration stops work; the benefit is that it
cannot produce a green run with a GO verdict containing nothing a model wrote. This fired twice for
real, on an exhausted credit balance.

**Build verification before human review, not after.** Costs a build per attempt, and runs are slower
for it. Without it, a reviewer's attention is spent on code that does not compile — and with a
generated target there is no hand-written fallback to catch that.

**Two human gates, not six.** Approving everything is theatre; approving nothing is negligence.
Sign-off sits at the design and the code change — the two points with real-world consequence — and a
HIGH-severity policy violation can add a third on any stage.

**Prompts and standards as markdown, not code.** Re-targeting the engine is configuration plus
markdown rather than a recompile. The cost is that prompt errors are runtime failures, mitigated by
failing at startup when a prompt or skill file is missing and by requiring every user prompt to carry
`{{answeredQuestions}}`.

**Checkpoints committed to git.** Run state, artifacts and reports are committed so a run is
accountable from the repository alone. The cost is commit noise — a server process writing to the
branch — and the committer is deliberately narrow for it: one explicit pathspec, never `git add -A`,
and it refuses to run mid-rebase or mid-merge.
