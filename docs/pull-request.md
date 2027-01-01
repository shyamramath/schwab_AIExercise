# Agentic SDLC orchestrator, and a URL shortener it built

An orchestration engine that drives a change through requirements → architecture → implementation →
{test, documentation} → release readiness as a **governed dependency graph**, and the `urlshortener`
module rebuilt from nothing by that engine.

The hand-written `urlshortener` is deleted. It is preserved on
[`handwritten-baseline`](../../tree/handwritten-baseline) and restorable with
`git checkout handwritten-baseline -- urlshortener`.

## What to read first

| Document | Covers |
| --- | --- |
| [`docs/decisions.md`](docs/decisions.md) | Every decision, why it was made, what it cost, how to reverse it |
| [`docs/architecture.md`](docs/architecture.md) | Execution model, gate semantics, failure handling |
| [`docs/greenfield-walkthrough.md`](docs/greenfield-walkthrough.md) | Request → applied code, and how to re-target the engine |
| `runs/<runId>/report.md` | A per-run account: what was asked, decided, verified, produced |

## The engine

Most of this codebase is governance, not agents. `PromptedAgent` is ~90 lines; the engine, gates and
policy rules are the bulk.

- **Reconciliation loop, not a call chain.** `advance()` reads persisted state each tick and takes
  whatever action that state implies. Resumability and backwards movement on rollback both fall out
  of that; the run survives a restart and resumes from its committed state.
- **Gates.** Entry gates refuse to dispatch; exit gates refuse to publish. Evaluated twice, to
  separate "the content is wrong" (retry) from "a human has not signed this off" (block).
- **Policy guardrails**, severity-graded: secrets, destructive schema changes, unvetted dependencies.
  A high-severity hit forces review even on a stage that needs no sign-off.
- **Two human gates** — the design, and the code change before it could merge. Approvals are scoped
  to (run, stage, revision) and record the content hash that was signed, so a rolled-back stage must
  be approved again on its new content.
- **Ask, don't assume.** An agent that cannot answer something from the request raises a question;
  the stage holds, nothing downstream runs, and the answer becomes run state every later stage reads.
- **Retry → rollback → re-plan → abort**, each bounded.
- **Build verification.** A proposed change is applied to a throwaway repository copy and the real
  build run against it *before* a human sees it. Failures return compiler errors to the agent inside
  the existing retry budget.
- **AI-DLC phases** — Inception, Construction, Validation — with run state snapshotted and committed
  at every boundary and every halt.
- **Generic by construction.** Prompts, engineering standards and offline templates are markdown
  under `resources/`, rendered with `{{placeholders}}` and overridable from disk. Re-targeting is
  configuration plus markdown, not a recompile.

## The URL shortener it produced

Run 1 generated 20 files — 13 main sources, 7 test classes — none written by hand. `mvn -pl
urlshortener test` is green with 24 tests, and the running service behaves:

| Request | Response |
| --- | --- |
| `POST /api/v1/links` | `201`, base62 code, short URL built from `app.shortener.base-url` |
| `GET /{code}` | `302` with the correct `Location` |
| `GET /nosuchcode` | `404` ProblemDetail naming the code |
| `POST` with `not-a-url` | `400` ProblemDetail naming the field |

Only `pom.xml` and `application.yml` are hand-seeded: `ChangeApplier` writes solely under
`src/main/java` and `src/test/java`, so build files and configuration cannot be generated. Widening
that write surface would weaken the guard that stops an agent writing anywhere interesting.

## What the governance actually caught

Worth reviewing, because it is the argument for the whole design:

- **A latent transaction bug that no automated gate could catch.** Run 1 proposed catching
  `DataIntegrityViolationException` and retrying inside the same `@Transactional` method. Spring has
  already marked that transaction rollback-only, so the retry's commit fails with
  `UnexpectedRollbackException`. It compiled, it would have passed its own unit tests (the retry is
  tested with a *mocked* repository, where no transaction exists), and it would have misbehaved only
  under a ~1-in-3.5-trillion code collision. The human gate caught it; the fix came back correct.
- **An over-engineered cleanup.** Run 2 designed a `@Scheduled` purge for expired idempotency keys.
  Expiry correctness lives in an `isExpired` check at lookup, and the datastore is in-memory — wiped
  on restart — so the scheduler bounded growth in a table that cannot grow across a restart. Rejected;
  the revision removed it and documented what changes when persistence becomes durable.
- **Exhausted API credits, loudly.** Run 2's implementation stage hit `HTTP 400: credit balance too
  low`. Because 4xx-other-than-429 is classified permanent, the fallback refused to degrade to
  templated output. Had it degraded, the run would have completed green with a GO verdict containing
  nothing a model wrote, and the only trace would have been a line in an audit payload.

## Verification

```bash
mvn test                # 122 orchestrator tests + 24 generated urlshortener tests
./scripts/validate.sh   # 57 assertions end to end; no API key required
```

`validate.sh` builds, boots the service, drives four runs, applies generated code to the real module,
compiles it, runs its tests, then reverts — and exits non-zero on any failure.

## State of the rebuild

| Run | Capability | Status |
| --- | --- | --- |
| 1 | Create a short link, resolve by redirect | **Complete and applied** |
| 2 | Caller aliases + idempotency | Inception complete and approved; implementation paused on API credits |
| 3–5 | Expiry; click analytics; rate limiting + caching | Not started |

Run 2 resumes with `POST /api/runs/run-5f32dafe/advance` — no rework, no re-approval.

## Known gaps

Recorded rather than hidden; see `docs/decisions.md` for the full set.

- Approvals are unauthenticated: any caller can approve as any name.
- `advance()` is synchronous, so a human action blocks for minutes.
- A human cannot raise a requirement mid-run; only agents can ask questions.
- Build verification copies the whole repository per attempt.
- Policy rules are textual regex over agent output, deliberately erring toward flagging.
- `ShortLinkService` builds the short URL and returns a response DTO, putting a presentation concern
  in the service layer.

## What this does not prove

The orchestration is proven. The *quality of what an LLM writes* is not, and no amount of
orchestration would prove it — the skills buy consistency, the gates and human review buy
correctness. Run 1's transaction bug scored clean on all 14 structural standards checks while being
mechanically broken, which is exactly that distinction.
