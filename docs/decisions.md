# Decision log

Project-level decisions, newest last. Per-run decisions — the questions agents asked, the answers
given, who approved what against which content hash — are not here; they are captured per run in
`runs/<runId>/state/<phase>.json` and committed automatically at each phase boundary.

Each entry records what was decided, why, and how to reverse it. "Reversible" means cheaply; most
of these are one config value.

---

## 1. The orchestrator governs; it does not just chain prompts

**Context.** Six LLM calls in sequence is a prompt chain. Nothing checks that generated "tests"
contain an assertion, nothing stops a change embedding a credential, nobody signs off before code
could merge, and when a human rejects a design there is no mechanism to invalidate what was derived
from it.

**Decision.** The engine's value is the machinery *between* the agents: entry/exit gates,
severity-graded policy rules, revision-scoped human approvals, retry → rollback → re-plan → abort,
an append-only audit trail, and metrics derived from that trail.

**Consequence.** Most of the code is governance, not agents. `PromptedAgent` is ~90 lines; the
engine and gates are the bulk.

---

## 2. Execution is a reconciliation loop, not a call chain

**Context.** A pipeline that advances by calling the next step cannot be resumed, cannot be pushed
backwards by a rollback, and cannot dispatch independent work in parallel.

**Decision.** `OrchestrationEngine.advance()` reads persisted state each tick and takes whatever
action that state implies. It never relies on where control happens to be.

**Consequence.** Resumability falls out for free, and a rollback can move a run backwards before it
moves forward. The cost is that every state transition must be persisted, and a bounded tick count
(`MAX_TICKS`) is needed to catch a pathological state machine.

---

## 3. Human approval at exactly two points

**Context.** Approving everything is theatre; approving nothing is negligence.

**Decision.** Sign-off is required at the **design** (before implementation effort is spent) and
the **code change** (before it could merge). Everything else runs unattended unless a policy
guardrail escalates it.

**Consequence.** A clean run needs two human decisions. A HIGH-severity policy violation can add a
third on any stage.

---

## 4. Approvals are scoped to (run, stage, revision)

**Context.** An approval that survives its content being rewritten is a rubber stamp.

**Decision.** `ApprovalEntity` stores the stage revision and the output hash that was signed. A
rolled-back stage increments its revision, so the previous approval no longer applies.

**Consequence.** Rejecting a design and re-running it requires approving the new design on its own
merits. Reversible: no.  This one should not be relaxed.

---

## 5. Agents propose; a separate explicit call applies

**Context.** For a system whose purpose is governance, auto-applying machine-written code to a real
codebase is the one thing it should not do.

**Decision.** A completed run writes nothing. `POST /api/runs/{id}/apply` writes the files, and
refuses anything not `PASSED`, not approved at the revision being applied, or resolving outside the
configured source and test roots.

**Consequence.** Applying is a deliberate act with its own audit event. Reversible: no.

---

## 6. Everything the agents are told lives in markdown, not Java

**Context.** Six `SYSTEM_PROMPT` string constants with a URL shortener baked into them. Re-targeting
the orchestrator meant recompiling it.

**Decision.** Prompts (`resources/prompts/`), offline templates (`resources/templates/`), and
engineering standards (`resources/skills/`) are markdown, loaded by `PromptLibrary` with
`{{placeholder}}` rendering and an optional on-disk override directory. The six agent classes
collapsed into one `PromptedAgent`; `AgentCatalog` still prefers a bespoke `Agent` bean per stage
if one is registered.

**Consequence.** Re-targeting is configuration plus markdown. The cost is that prompt errors are
runtime failures, mitigated by failing at startup when a prompt or skill file is missing and by
requiring every user prompt to reference `{{answeredQuestions}}`.

---

## 7. Agents ask instead of assuming

**Context.** `RequirementsAgent` was instructed to list each ambiguity "followed by the specific
assumption you are proceeding under". It resolved ambiguity by guessing, and the human's only input
was a yes/no on the guess, after it was already baked into the design.

**Decision.** An agent that cannot answer something from the request raises it as a question. The
stage holds in `BLOCKED_ON_CLARIFICATION`, nothing downstream runs, and the answer becomes run state
every later stage reads. Questions carry *why they matter*, are scoped to (run, stage, revision)
like approvals, and cannot block twice once answered.

**Consequence.** An under-specified request now needs a human present mid-run. Bounded by
`max-clarification-rounds` (default 2), after which the agent must proceed on stated assumptions.

---

## 8. Standards are composed per stage, and say whether they are enforced

**Context.** Construction was asked to write code with no statement of how this codebase expects code
to be written.

**Decision.** Seven skills in `resources/skills/`, selected per stage via `orchestrator.skills.<STAGE>`.
The test stage gets testing standards; implementation gets coding standards; neither carries the
other's rules. A standard that is machine-checked says **Enforced** and names the gate or policy
rule that checks it.

**Consequence.** A reader can tell enforcement from advice. `GET /api/config/stages/{stage}/system-prompt`
returns exactly what an agent will be sent.

---

## 9. A proposed change is compiled and tested before a human sees it

**Context.** A stage could emit code that does not compile and the exit gate would pass it to an
approver. With the target system generated rather than hand-written, there is no fallback to catch
that.

**Decision.** `BuildVerifier` applies the change to a throwaway repository copy and runs the real
build. A failure becomes a retry reason carrying the compiler errors, inside the existing retry
budget. The test stage is verified together with the implementation it tests.

**Consequence.** Runs are slower — a build per attempt. `SKIPPED` is deliberately distinct from
`PASSED`: a build tool that could not run is not evidence the code works.

**Reversible:** `orchestrator.verify-build: false`.

---

## 10. Stages group into AI-DLC phases, and each boundary is a checkpoint

**Context.** Flat stages gave no unit a human reasons about, and run state lived only in one
machine's H2 database.

**Decision.** Inception (requirements, architecture), Construction (implementation, test,
documentation), Validation (release readiness). Phases are not a second scheduler — the DAG still
decides what runs when. `CheckpointService` writes `runs/<runId>/state/<phase>.json` at each
boundary and whenever the run stops for a human; `GitCheckpointCommitter` commits it.

**Consequence.** A run's history is readable from the repository alone. A phase-completion
checkpoint is attributed to the phase that *completed*, not the one the run moved into.

**Reversible:** `orchestrator.checkpoint-enabled` / `checkpoint-commit`.

---

## 11. The committer is deliberately narrow

**Context.** Automatically committing from a server process can destroy work in progress.

**Decision.** It stages only the one snapshot file by explicit path — never `git add -A` — refuses
to run mid-rebase or mid-merge, skips an unchanged snapshot, and swallows git failures because a
checkpoint records work already done.

**Consequence.** It cannot sweep up unrelated changes. It also cannot commit anything else, which is
the point.

---

## 12. Fallback to templated output only on transient failures

**Context.** `ClaudeLlmClient` hardcoded `claude-sonnet-4-5`, which was **retired on 2026-11-30**.
Every call would 404, `FallbackLlmClient` would absorb it, and the run would pass every gate and
return a GO verdict containing nothing a model wrote — the only trace a line in an audit payload.

**Decision.** 429, 408 and 5xx are transient and may be worked around. Every other 4xx — bad key,
retired model, malformed request — propagates and fails the run. The engine rethrows a permanent
failure immediately rather than burning the retry budget, and resets the stage to `PENDING` so
fixing the configuration and calling `/advance` resumes the run.

**Consequence.** A misconfiguration is loud. This is the difference between "the pipeline works" and
"the pipeline appears to work".

---

## 13. Model and token ceiling are configuration

**Context.** See 12 — a hardcoded model name became wrong with time. Separately, `max_tokens: 4096`
truncates a stage asked to emit several complete files, and the exit gate then reports the symptom
("produced no files") rather than the cause.

**Decision.** `orchestrator.llm.model` (default `claude-sonnet-5`), `max-tokens` (32768), and
`api-url` are all configurable. A response with `stop_reason: max_tokens` is logged as truncated.

**Consequence.** Switching model or pointing at a gateway is a config change.

---

## 14. The API key is never read from a committed file

**Context.** `orchestrator.llm.api-key` lives in `application.yml`, which is committed. A key there
is a committed credential — exactly what `skills/security.md` forbids.

**Decision.** The key is resolved in code: the property if non-blank, otherwise the
`ANTHROPIC_API_KEY` environment variable. The committed placeholder stays empty.

**Why in code rather than a property default:** `api-key: ""` makes the property *present and
empty*, so a `${orchestrator.llm.api-key:${ANTHROPIC_API_KEY:}}` default never evaluates — the
environment variable was silently ignored and runs quietly used templated output.

---

## 15. The hand-written urlshortener was deleted and is being rebuilt by the pipeline

**Context.** `urlshortener/` was hand-written, which made the orchestrator an annotator of existing
code rather than a producer of it. Every run planned a hypothetical change to code that already
worked.

**Decision.** Deleted. The application is rebuilt through the pipeline as a sequence of governed
runs.

**Preserved at:** branch `handwritten-baseline` (commit `836293e`).
**Recover with:** `git checkout handwritten-baseline -- urlshortener`

**Prerequisites that had to land first:**
- Build verification (9), or nothing would catch bad output with no fallback to compare against
- The engine's own tests decoupled from the target existing (`EmptyTargetTest`), or deleting the
  target would break the thing doing the generating
- A seed skeleton, because `ChangeApplier` cannot write build files
- Phases and checkpoints (10), because this is a *sequence* of runs whose state must accumulate
  reviewably

---

## 16. Only `pom.xml` and `application.yml` are seeded

**Context.** `ChangeApplier` writes solely under `src/main/java` and `src/test/java`. A generated
Spring Boot application would have no build file and no configuration — no datasource, no port.

**Decision.** Seed the build file and configuration; generate everything else, including the
`@SpringBootApplication` entry point, which is code.

**Rejected alternative:** widening the allowed write roots to include `src/main/resources`. That
weakens the guard that stops an agent writing anywhere interesting, in exchange for letting it
generate a file that is infrastructure rather than feature work.

---

## 17. `system-context.md` states what to build, not what exists

**Context.** It described the module's classes and behaviour as established fact. Against an empty
tree that is a prompt telling agents to call into code that is not there.

**Decision.** It now states what to build, which dependencies are genuinely on the build (verified
against the pom), which configuration keys exist, and that nothing else may be assumed present.
`focus-files` is emptied — there is nothing to inline yet, and the source tree listing is always
included so each run sees what earlier runs produced.

---

## 18. The rebuild is five runs, smallest first

**Context.** One run producing an entire application is unreviewable and would exceed any sane token
ceiling.

**Decision.** Core (create + redirect) → aliases and idempotency → expiry → click analytics → rate
limiting and caching. Each independently gated, approved, verified, applied, and checkpointed.

**Consequence.** Run 1 is the decision point. If its output is weak, stop and reconsider rather than
compounding. The application accumulates as a sequence of reviewed changes rather than one dump.

---

## 19. Reviewer feedback is per-run memory; skills are cross-run memory

**Context.** Rejecting a stage rolled its output back and re-ran the agent with identical inputs -
the reviewer's reasoning stayed in the approval record and never reached a prompt. Fixed by
carrying `ReviewerFeedback` on `RunView` into a `{{reviewerFeedback}}` placeholder.

But that feedback is scoped to its run. When run 1 was restarted as a fresh run, the same agent
proposed the same transaction approach again, because the lesson lived only in the run that learned
it.

**Decision.** Two tiers, deliberately:
- **Per-run**: answered clarifications and reviewer rejections, carried on `RunView`. They are facts
  about *this* change and must not leak into unrelated work.
- **Cross-run**: `resources/skills/*.md`. A rejection that reveals a *class* of mistake - not a
  detail of one change - gets promoted into a skill, or it is re-litigated on every future run.

**Consequence.** Reviewing is not free: a rejection worth making twice is a skill that has not been
written yet. Two have been promoted so far - the transaction-retry rule in `java-spring-boot.md`,
and the `@ExtendWith(MockitoExtension.class)` rule in `testing-standards.md` after generated tests
failed with null collaborators.

---

## 20. Run 1 aborted once, mostly on orchestrator infrastructure

**Context.** `run-9a8c1d81` reached the test stage and aborted. Four of its six verification
attempts failed as "did not finish within 300s".

**Cause.** The sandbox ran `mvn test` across the whole reactor, so each verification also ran the
orchestrator's own 115 tests and their Spring contexts. The agent was told "timeout", which is
unactionable, and spent its retry and revision budget without ever hearing the real problem. One
attempt did complete and found a genuine defect: `@Mock` fields with no
`@ExtendWith(MockitoExtension.class)`.

**Decision.** Verification is scoped with `-pl urlshortener` and the timeout raised to 900s. The
abort itself was correct behaviour - the gate refused to pass tests that do not pass - but it was
measuring the wrong thing.

**Consequence.** A verification that reports "timeout" is a bug in the harness, not a verdict on the
change. Worth watching for.

---

## 21. Reports are rendered from the committed snapshot, not the database

**Context.** Checkpoints held everything that happened, but JSON is a record rather than an account.
Worse, a run whose database rows were gone could not be reported at all - nothing could read the
committed format back, which made "the committed snapshot is the portable record" aspirational.

**Decision.** `RunReportService` renders a run phase by phase from its snapshot, falling back to the
committed file when the run is no longer live. Written to `runs/<runId>/report.md` whenever a run
settles, and served at `GET /api/runs/{id}/report`.

**Consequence.** A run is accountable from the repository alone. Terminal transitions reached via
`replanOrFail` are now checkpointed too - without that, an aborting run froze its committed record
at whatever it was doing beforehand.

---

## 22. Verification must measure the change, not the harness

**Context.** Three separate times, verification reported a failure that was not about the change.

1. It ran `mvn test` across the whole reactor, so the orchestrator's own test suite ran on every
   attempt. Four of six attempts in run-9a8c1d81 died as "did not finish within 300s".
2. It ran `test-compile` on the implementation stage, compiling the previous run's tests against
   signatures the approved design had deliberately changed. Any signature change failed no matter
   how correct it was, because updating those tests is the TEST stage's job and that runs later.
3. It gave the test agent compiler errors about test files it had never been shown. In
   run-86e6dc9f it spent six attempts failing on the same three files and invented a test for a
   class that does not exist.

**Decision.** Scope to the target module (`-pl urlshortener`); compile main sources only on the
implementation stage; inline every existing test into the TEST stage's prompt and require it to
repair what the change broke.

**Consequence.** Three runs were lost to these, all of them reported as "the build failed" - which is
true and useless. A verification that cannot judge a change is not a verdict on it, and the same
transient-versus-permanent distinction the LLM client already makes should apply here too. Not yet
implemented: a non-diagnostic verification failure still consumes a retry.

---

## 23. The retry ceiling is higher than it should be

**Context.** `maxRetries: 2` per attempt and `max-revisions: 2` per stage multiply: one stage can
burn six full generations before aborting. Each is ~500 lines against an ~18KB prompt.

**Decision.** Unchanged for now, and recorded as a known cost. It was sized when failures were
assumed to be informative; with three harness bugs it instead meant six expensive ways to learn
nothing.

**Consequence.** Worth lowering once verification failures are reliably diagnostic, so a genuinely
wrong change fails fast and cheap.

---

## 24. A stage can delete tests and every gate stays green

**Context.** Run `run-eef8cfdd` completed, passed every gate, returned GO, and was applied. While
repairing `ShortenerPropertiesTest` for a changed constructor arity, the test stage replaced five
tests with one:

```
- constructor_acceptsValidValues
- constructor_rejectsBlankBaseUrl            removed
- constructor_rejectsNullBaseUrl             removed
- constructor_rejectsNonPositiveCodeLength   removed
- constructor_rejectsNonPositiveMaxAttempts  removed
+ constructor_storesAllProvidedValues
```

Every validation test for the configuration record is gone. The module total rose 24 to 28, which
reads as progress but is +8 in `ShortLinkServiceTest` masking -4 here.

**Why nothing caught it.** The TEST exit gate checks that `@Test` methods *exist*. Build verification
checks the suite *passes*. Neither compares what a repaired file contains against what it replaced,
and fewer tests still pass. A stage can quietly drop assertions and every gate reports green.

`test.system.md` already instructs the agent to carry forward every test a file contains and
explicitly forbids deleting a test to make the build pass. It did it anyway. **An instruction is not
a control** - that distinction is the whole reason the skills mark only genuinely checked rules as
**Enforced**, and this one was never enforced.

**Decision.** Recorded rather than fixed. The fix is cheap and obvious - count test methods per
repaired file, fail the exit gate on a decrease - but three verification bugs have already cost runs
on this exact surface, and shipping a fourth in haste would be worse than carrying a documented gap.

**Consequence.** Until it is enforced, a reviewer must diff the test files a run repaired, not just
read the passing count. The run's own artifacts make that possible: `runs/run-eef8cfdd/4-test.md`
holds exactly what the stage emitted.

**What a fix looks like:** in the TEST exit gate, for every emitted file that already exists, parse
the `@Test` count in both and reject when the new one is lower. Cheap, mechanical, and it turns an
instruction into a control.
