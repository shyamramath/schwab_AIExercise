# Where things stand

As of 2027-01-01, on branch `urlshortener-capabilities-2-5` (7 commits ahead of `main`).

Paused: the Anthropic API credit balance is exhausted, so nothing agent-driven can run. Everything
below that does not need a model still works.

---

## What exists

| | |
| --- | --- |
| Orchestrator | 84 Java files, 5,434 lines, **129 tests green** |
| Prompts, skills, offline templates | 27 markdown files |
| Generated `urlshortener` | 13 main sources (379 lines), 7 test classes (389 lines), **24 tests green** |
| End-to-end validation | `./scripts/validate.sh` — 57 assertions, needs no API key |

The orchestrator is complete against what it set out to do. The URL shortener is one capability in
of five.

## The four runs

| Run | Capability | Outcome |
| --- | --- | --- |
| `run-b2f55838` | Core: create a short link, resolve by redirect | **PASSED, applied** |
| `run-9a8c1d81` | Core (first attempt) | Aborted — test stage, verification ran the whole reactor |
| `run-5f32dafe` | Aliases + idempotency | Aborted — credits exhausted mid-implementation |
| `run-86e6dc9f` | Aliases + idempotency (retry) | Aborted — test stage could not see the tests it had to repair |
| `run-c268036b` | Aliases + idempotency (retry) | Died on the first call — credits exhausted |

One of five capabilities shipped. Every run's state, decisions and audit trail are committed under
`runs/<runId>/`, with a readable account in `runs/<runId>/report.md`.

## What the governance actually caught

This is the part worth keeping, because it is the argument for building any of it.

**A latent transaction bug no automated gate could find.** Run 1 proposed catching
`DataIntegrityViolationException` and retrying inside the same `@Transactional` method. Spring has
already marked that transaction rollback-only, so the retry's commit fails with
`UnexpectedRollbackException`. It compiled. It would have passed its own unit tests, because the
retry is tested with a *mocked* repository where no transaction exists. It would have misbehaved
only under a roughly 1-in-3.5-trillion code collision. A human reading the diff caught it; the
regenerated fix - `REQUIRES_NEW` on a separate bean, so the call crosses a Spring proxy - was
correct first time, and its javadoc explained the failure mode rather than asserting the fix.

**Over-engineering, caught by asking what something was for.** Run 2 designed a `@Scheduled` purge
for expired idempotency keys. Expiry correctness lives in a timestamp check at lookup, and the
datastore is in-memory, wiped on restart - so the scheduler bounded growth in a table that cannot
grow across a restart. Rejected; the revision removed it and documented what changes when
persistence becomes durable.

**Silent degradation, refused.** Twice the API returned HTTP 400 for an exhausted balance. Because
4xx-other-than-429 is classified permanent, the fallback refused to substitute templated output. Had
it degraded, those runs would have completed green with a GO verdict containing nothing a model
wrote, and the only trace would have been a line in an audit payload.

**Standards produce consistency, not correctness.** Run 1's generated code scored 14/14 on a
structural check of the Spring Boot and coding standards - constructor injection, transaction
placement, records for DTOs, `ProblemDetail` errors, validation as annotations - *while containing
the transaction bug above*. That gap is the whole case for keeping human review.

## What it cost, honestly

Run 2 consumed more API budget than run 1 produced and shipped nothing. Two causes:

1. **Harness bugs, not model failures.** Three times verification measured the wrong thing: it ran
   the whole reactor (so the orchestrator's own 115 tests ran on every attempt, and four of six
   attempts died on unactionable timeouts); it compiled the previous run's tests against
   deliberately-changed signatures (a deadlock - any signature change fails no matter how correct);
   and it gave the test agent compiler errors about files it had never seen (six attempts failing on
   the same three files, and on one attempt inventing a test for a class that does not exist).
2. **The retry budget amplifies every such bug.** `maxRetries: 2` × `max-revisions: 2` means one
   stage can burn six full generations - each ~500 lines against an ~18KB prompt - before aborting.
   When the feedback is non-diagnostic, that is six expensive ways to learn nothing.

All three verification bugs are fixed and pinned by tests. The retry ceiling is not yet lowered, and
probably should be.

## What is left

**Blocked on credits:**
- Run 2 restart — aliases and idempotency. Design decisions are settled and can be stated up front,
  so Inception should pass without clarification rounds.
- Runs 3–5 — expiry, click analytics, rate limiting and caching.

**Not blocked, not done:**
- `scripts/validate.sh` has not been re-run since phases, checkpoints, reports, reviewer feedback
  and the verification fixes landed. It needs no API key.
- README does not document `GET /api/runs/{id}/report`.
- `docs/decisions.md` stops at entry 20; the report service, the unreadable-committed-state bug, and
  the three verification-scope bugs are not yet entries.

**Known gaps, recorded and unaddressed:**

| Gap | Consequence |
| --- | --- |
| Approvals are unauthenticated | Any caller can approve as any name |
| `advance()` is synchronous | A human action blocks for minutes; HTTP calls time out and have to be polled around |
| A human cannot raise a requirement mid-run | Only agents raise questions; a reviewer's new constraint has to be smuggled into an answer |
| Verification copies the whole repository per attempt | Wasteful; a worktree or overlay would be better |
| Retry × revision ceiling is 6 generations per stage | Expensive when something is genuinely wrong |
| `ShortLinkService` builds the short URL and returns a DTO | Presentation concern in the service layer |
| Fingerprint canonicalisation depends on the alias charset | `longUrl=…&alias=…` is injective only because `&` is forbidden in an alias |

## What I would do differently

**Verify the right thing before spending on generation.** Every one of the three costly failures was
a harness bug that a single dry run would have exposed — applying a hand-written change through the
same path and watching what verification reported. I instead discovered each one by burning a run.

**Make non-diagnostic failures cheap.** A verification that reports "timeout" or names files the
agent cannot see should not consume a retry. Distinguishing "the change is wrong" from "the harness
could not judge it" is the same distinction the LLM client already makes between transient and
permanent failures, and verification should make it too.

**Promote lessons sooner.** Reviewer feedback is per-run; skills are cross-run. Two lessons were
promoted into skills only after a second run re-made the same mistake. The signal for "this belongs
in a skill" is a rejection you would make twice.

## Resuming

```bash
# once credits are available
mvn -pl orchestrator spring-boot:run          # ANTHROPIC_API_KEY in the environment
curl -X POST localhost:8081/api/runs -H 'Content-Type: application/json' \
  -d '{"scenarioTag":"brownfield","featureRequest":"..."}'
```

`docs/greenfield-walkthrough.md` has the full request-to-applied-code sequence.
`docs/decisions.md` has why each choice was made and how to reverse it.
