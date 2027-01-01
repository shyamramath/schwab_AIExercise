## Normalized Problem Statement
The request below is to be delivered against the existing service as a `ambiguous` change.
Restated in engineering terms: expose the described behaviour through the system's existing
layering, without changing the semantics of the paths already in production.

Raw request as received:
Links should expire, somehow. Make it work sensibly.

ANSWERED_QUESTIONS (a human has already answered these - treat them as settled requirements and do
not ask them again):
- Q: Should expiry be an absolute timestamp supplied per link, or a TTL measured from creation?
  ANSWER (from shyamramath): TTL measured from creation, with a configurable default. An absolute timestamp pushes clock-skew handling onto every caller.
- Q: What should a request for an expired link return - 404, or 410 Gone?
  ANSWER (from shyamramath): 410 Gone. The link existed and no longer does - 404 would be indistinguishable from a code that was never issued.
- Q: Are expired links purged, or retained so their click analytics still resolve?
  ANSWER (from shyamramath): Retained. Click analytics for an expired link must still resolve; every read path filters on expiry instead.

## Scope
- Service-layer behaviour required to satisfy the request.
- Any REST surface (request/response DTOs, status codes, validation) the request implies.
- Persistence or caching changes strictly needed to support the above.
- Unit and integration coverage for the new behaviour.

## Open Questions
- Q: Should expiry be an absolute timestamp supplied per link, or a TTL measured from creation?
  WHY: An absolute timestamp is a column set at creation; a TTL is a policy applied at read time,
  and the two produce different method signatures and different stored state.
- Q: What should a request for an expired link return - 404, or 410 Gone?
  WHY: Determines whether this reuses the existing not-found exception or needs a new exception and
  a new mapping in the global exception handler.
- Q: Are expired links purged, or retained so their click analytics still resolve?
  WHY: Purging needs a scheduled job and loses history; retaining needs every read path to filter
  on expiry, including the cached redirect path.

## Assumptions
- Persistence durability is unspecified. Assumption: the existing in-memory datasource is
  acceptable, because every other feature in this module already relies on it.
- Authentication and authorization are unspecified. Assumption: the endpoint inherits the module's
  current posture; adding auth is explicitly out of scope for this change.
- Expected traffic volume is unspecified. Assumption: the existing cache and rate limiter are
  sufficient; no new infrastructure is introduced.

## Acceptance Criteria
- The described behaviour is reachable over HTTP and returns the documented status codes.
- Invalid input is rejected with a 400 and a structured error body from the existing handler.
- Existing behaviour is unchanged (regression-free).
- New behaviour is covered by at least one unit test and one integration test.
