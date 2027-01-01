# The three scenarios

Greenfield, brownfield and ambiguous, each shown as it actually ran. Every claim below is traceable
to a committed run under `runs/<runId>/` — the stage artifacts, the phase snapshots, and a
`report.md` rendering the whole thing.

```mermaid
flowchart LR
    REQ["request"] --> TAG{"scenarioTag"}
    TAG -->|greenfield| G["no existing code<br/>to reference"]
    TAG -->|brownfield| B["full source of the files<br/>most likely to change"]
    TAG -->|ambiguous| A["the files the ambiguity<br/>bears on"]
    G --> D["design stage"]
    B --> D
    A --> D

    classDef tag fill:#fff3cd,stroke:#b8860b,color:#5c4400
    classDef ctx fill:#e8f0fe,stroke:#3c6ea5,color:#14304d
    class TAG tag
    class G,B,A,D,REQ ctx
```

`scenarioTag` is not cosmetic: it selects which existing source the design stage is shown as real
context (`orchestrator.focus-files.<tag>`), so the same engine reasons differently about a new
capability than about an extension to existing code.

| Scenario | Run | Outcome | Evidence |
| --- | --- | --- | --- |
| Greenfield | `run-b2f55838` | PASSED, 6/6 stages, **applied to the repository** | `runs/run-b2f55838/` |
| Brownfield | `run-86e6dc9f` | ABORTED at 4/6 — the gates refused to release it | `runs/run-86e6dc9f/` |
| Ambiguous | `run-fdf45110` | PASSED, 6/6 stages | `runs/run-fdf45110/` |

Two of these ran against `claude-sonnet-5`. The ambiguous run used the deterministic template client
because the API credit balance was exhausted by then — the orchestration is byte-for-byte the same
path, but its *content* is templated rather than reasoned, and it is labelled as such throughout.
Honest framing matters more here than a complete-looking table.

---

## Greenfield — a capability that does not exist yet

**Request:** *"Build the core of the URL shortener: an endpoint that accepts a long URL and returns a
short link with a generated code, and a redirect endpoint that resolves a short code back to its long
URL. Include the Spring Boot application entry point, the persistence layer, domain exception
handling, and tests."*

Run `run-b2f55838`, against an **empty module** — only `pom.xml` and `application.yml` existed.

### Decomposition

The Requirements agent normalised the request into scope, acceptance criteria and assumptions, then
the Architect decomposed it into components before any code was written:

| Layer | Components it identified |
| --- | --- |
| Entry point | `UrlShortenerApplication` |
| Configuration | `ShortenerProperties` bound to the seeded `app.shortener.*` keys |
| Persistence | `ShortLink` entity, `ShortLinkRepository` |
| Behaviour | `ShortLinkService`, `CodeGeneratorService` |
| REST surface | `ShortLinkController`, `RedirectController` |
| Errors | two domain exceptions plus `GlobalExceptionHandler` |

It also decided what *not* to do, and said why: a 302 rather than a 301 so future click analytics stay
accurate, and the collision-retry budget bounded by `code-generation-max-attempts` with the database
unique index as the actual guarantee.

### Orchestration

Inception → Construction → Validation, with two human gates:

1. **Design gate.** Approved after review. Inception complete, checkpointed and committed.
2. The Implementation agent asked whether it should emit tests, was told a separate TEST stage owns
   them, and regenerated — 2 attempts.
3. Its output was compiled in a throwaway repository copy *before* reaching a reviewer.
4. **Code gate.** Approved. 13 files.
5. TEST and DOCUMENTATION dispatched **in parallel** — both depend only on IMPLEMENTATION.
6. RELEASE_READINESS as the synchronisation barrier: **GO**.

### Validation

- Build verification compiled the change in a sandbox before human review.
- The TEST stage's output was verified by a real `mvn -pl urlshortener test` against implementation
  and tests together — passed first attempt.
- After `POST /apply` wrote 20 files, the module built green with **24 tests**.
- The running service was exercised by hand: `201` with a base62 code, `302` to the right `Location`,
  `404` ProblemDetail naming an unknown code, `400` ProblemDetail naming an invalid field.

**This is the scenario that produced shipping code.** The 13 main sources and 7 test classes in
`urlshortener/` came from this run.

---

## Brownfield — extending code that already exists

**Request:** *"Let a caller supply their own short alias instead of a generated code… Also make link
creation safe to retry: an `Idempotency-Key` header on a repeat request must return the originally
created link rather than creating a second one."*

Run `run-86e6dc9f`, against the 13 files greenfield produced. `focus-files.brownfield` showed the
design stage the **full source** of the seven files it was most likely to change, so it reasoned
about real signatures rather than inventing them.

### Decomposition

It distinguished what to change from what to leave alone — the mark of brownfield reasoning:

- **Unchanged, explicitly:** `ShortLink` (the existing `code` column and unique index already serve as
  the namespace for both generated codes and aliases), `CodeGeneratorService` (invoked only when no
  alias is supplied), `ShortLinkRepository` (`existsByCode` reused for alias-uniqueness).
- **Extended:** `CreateShortLinkRequest` gains an optional validated `alias`; `ShortenerProperties`
  gains two components, each with `@DefaultValue` **so the seeded `application.yml` need not be
  touched** — it reasoned correctly about a file it is not permitted to write.
- **New:** `IdempotencyKeyRecord`, its repository, a dedicated `IdempotencyService`, three domain
  exceptions.

### Orchestration

This run is the more instructive one, because the governance did its job by **stopping**:

1. Requirements raised a question that changes the data model — *"If the same `Idempotency-Key` is
   replayed with a different body, return the original link or reject as a conflict?"* — and held.
2. Answered: reject with `409`, compared via a SHA-256 fingerprint. The reviewer added a second
   requirement the agent had not asked about: key expiry, since an unbounded idempotency table is a
   latent operational problem.
3. A second round asked for the alias character set and length — *"observable API behaviour, not an
   internal implementation detail"*. Answered with a precise spec bounded by the existing
   `@Column(length = 32)`.
4. **Design gate: rejected.** The design added a `@Scheduled` purge for expired keys. Expiry
   correctness lives in a timestamp check at lookup, and the datastore is in-memory and wiped on
   restart — so the scheduler bounded growth in a table that cannot grow across a restart. The
   revision removed it and documented what changes when persistence becomes durable.
5. Design approved at revision 1. Implementation produced 11 files, verified, approved.
6. **TEST stage failed, and the run ABORTED.**

### Validation

The abort is the point. The TEST stage could not make the build pass, so release readiness was never
reached and nothing was applied.

The cause was a defect in the harness, not the generated code: the test agent was never shown the
existing tests, and a signature change had broken three of them. Given only compiler errors it spent
six attempts failing on the same files and invented a test for a class that does not exist. Fixed —
`{{existingTests}}` now inlines every test and the instructions require repairing what the change
broke, pinned by `ExistingTestVisibilityTest`.

**What this scenario demonstrates:** the gates refused to release a change whose tests did not pass,
across three attempts and two revision budgets, and declined to produce a GO verdict. That is the
correct behaviour even though the underlying cause was mine.

---

## Ambiguous — a request that cannot be built as stated

**Request:** *"Links should expire, somehow. Make it work sensibly."*

Run `run-fdf45110`. **Template-backed:** credits were exhausted, so the agent content is deterministic
rather than reasoned. The orchestration path, gates, clarification loop and checkpointing are
identical to a live run.

### Decomposition

The decomposition here is of the *ambiguity*, before any of the work. Three questions, raised before a
single component was named, each stating what changes either way:

| Question | Why it mattered |
| --- | --- |
| Absolute timestamp per link, or a TTL from creation? | A timestamp is a column set at creation; a TTL is a policy applied at read time. Different stored state, different signatures. |
| Expired link returns `404` or `410 Gone`? | Determines whether this reuses the existing not-found exception or needs a new one and a new handler mapping. |
| Are expired links purged, or retained so analytics still resolve? | Purging needs scheduled work and loses history; retaining needs every read path to filter on expiry, including the cached redirect path. |

Nothing downstream ran while any question was open — `ARCHITECTURE` through `RELEASE_READINESS` all sat
at `PENDING`, with no output.

### Orchestration

1. `BLOCKED_ON_CLARIFICATION` at REQUIREMENTS, run halted, checkpoint committed.
2. Answered: TTL from creation; `410 Gone`; rows retained with read paths filtering on expiry.
3. Requirements **re-ran with the answers as settled requirements** — answers become run state every
   later stage reads, not just a note on the stage that asked.
4. Design gate → approved. Code gate → approved. TEST ∥ DOCUMENTATION → RELEASE_READINESS: **GO**.
5. PASSED, 6/6 stages, 3 questions, 2 approvals, 29 audit events.

### Validation

- Every question carries `whyItMatters`; a question a human cannot act on is not a question.
- Questions are scoped to `(run, stage, revision)`, so a re-planned stage asks afresh rather than
  inheriting answers about output since discarded.
- An answered question cannot block the stage again — without that guard, an agent restating its
  questions would deadlock its own stage.
- `max-clarification-rounds` (default 2) bounds the loop: after that the agent must proceed on stated
  assumptions rather than asking forever.
- Both questions *and* answers are in the audit trail and the committed checkpoint, so the record
  shows what was unclear and who resolved it.

**The contrast worth noting:** the greenfield request above, which was specific, raised **no**
clarification at requirements. The mechanism fires on genuine ambiguity rather than on every run.

---

## Running them yourself

```bash
mvn -pl orchestrator spring-boot:run          # :8081
./scripts/validate.sh                         # drives all three, 57 assertions, no API key needed
```

`validate.sh` sections 3, 5 and 6 cover greenfield end-to-end, the ambiguous clarification loop, and
rejection-driven rollback respectively. See `docs/testing.md` for what it does and does not prove.
