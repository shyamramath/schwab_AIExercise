# Run report: run-eef8cfdd

| | |
| --- | --- |
| Status | **BLOCKED_ON_CLARIFICATION** |
| Phase reached | Inception |
| Scenario | `brownfield` |
| Started | 2027-01-01T22:36:32.641937Z |
| Agents backed by | Agents are backed by: claude-live(claude-sonnet-5) |

## The request

> Let a caller supply their own short alias instead of a generated code, rejecting the request if that alias is already taken. Also make link creation safe to retry: an Idempotency-Key header on a repeat request must return the originally created link rather than creating a second one. Settled decisions you do not need to ask about: a replayed key whose request body differs returns 409 Conflict, compared via a SHA-256 fingerprint of the normalised body; keys expire after a configurable window defaulting to 24 hours, enforced by a timestamp comparison at lookup with no scheduled purge and no background cleanup; aliases match ^[A-Za-z0-9_-]{3,32}$ case-sensitively within the existing 32-character code column, and api, h2-console, actuator, error and favicon.ico are reserved and rejected with 409 from a configurable list.

## Summary by phase

| Phase | Intent | Stages | Outcome |
| --- | --- | --- | --- |
| **Inception** | Intent is clarified and a design is agreed | 1 | BLOCKED_ON_CLARIFICATION |
| **Construction** | The change is implemented, tested, and documented | 0 | not reached |
| **Validation** | The accumulated evidence is judged fit to release | 0 | not reached |

## Inception

*Intent is clarified and a design is agreed*

### REQUIREMENTS — BLOCKED_ON_CLARIFICATION

- Agent attempts: 2 (retried)
- Stopped to ask a human: 2 time(s)
- Output hash: `88c8208b49bc3e13…`

## What a human decided

### Questions the agents could not answer themselves

**REQUIREMENTS asked:** On a successful idempotent replay (matching key + fingerprint), should the response carry the same HTTP status as the original creation (e.g. `201 Created`) or a different status to signal a replay (e.g. `200 OK`)?

*Why it mattered:* This is an observable part of the API contract; it determines the exact status code the controller returns and what any client/integration test must assert, and changing it later would be a breaking contract change.

**shyamramath answered:** 201 Created, identical to the original creation - same status, same body. Replay the original response rather than signalling that it was a replay.

Reasoning: a client retries precisely because it never saw the first response, so it cannot distinguish a first call from a replay and should not have to. If the contract is that a retry is safe, the contract should be that a retry is indistinguishable. Returning 200 on replay forces every caller to treat two success codes as one logical outcome, and any client that branches on 201-versus-200 is relying on something it cannot reliably observe. This is also what Stripe and the IETF idempotency-key draft both settled on.

Do not add a header or body field marking the response as a replay either - same reasoning. If an operator needs to see replay behaviour, the audit log is the place for it, not the API contract.

**REQUIREMENTS asked:** When a creation attempt under a given Idempotency-Key fails (e.g., alias taken, alias reserved, invalid alias format), should that failure be cached against the key so a retry with the same key+body replays the same failure verbatim — or should only successful creations be idempotency-protected, so a retry after a failure always re-validates from scratch?

*Why it mattered:* This determines the shape of the idempotency store (whether it must persist failure status+body for every outcome, not just successes) and the observable retry semantics (a caller who retries after fixing nothing would either get the same error replayed forever, or get a fresh validation attempt each time). It changes both the data model and the API's observable behavior, so it isn't safe to default.

*Unanswered.*

## Timeline

Every state transition, in order. This is the audit trail, not a summary of it.

| # | Event | Stage | Detail |
| --- | --- | --- | --- |
| 1 | `RUN_STARTED` | — | Run started for scenario 'brownfield' |
| 2 | `LLM_MODE_SELECTED` | — | Agents are backed by: claude-live(claude-sonnet-5) |
| 3 | `STAGE_STARTED` | REQUIREMENTS | Entry gate passed; dispatching PromptedAgent (revision 0) |
| 4 | `CLARIFICATION_REQUESTED` | REQUIREMENTS | Awaiting answer: On a successful idempotent replay (matching key + fingerprint), should the response carry the same HTTP status as the original creation (e.g… |
| 5 | `CLARIFICATION_ANSWERED` | REQUIREMENTS | On a successful idempotent replay (matching key + fingerprint), should the response carry the same HTTP status as the original creation (e.g. `201 Created`) … |
| 6 | `STAGE_REPLANNED` | REQUIREMENTS | Every question answered; re-running this stage with the answers in context (clarification round 1) |
| 7 | `STAGE_STARTED` | REQUIREMENTS | Entry gate passed; dispatching PromptedAgent (revision 0) |
| 8 | `CLARIFICATION_REQUESTED` | REQUIREMENTS | Awaiting answer: When a creation attempt under a given Idempotency-Key fails (e.g., alias taken, alias reserved, invalid alias format), should that failure b… |

