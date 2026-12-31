## Normalized Problem Statement
The request below is to be delivered against the existing service as a `{{scenarioTag}}` change.
Restated in engineering terms: expose the described behaviour through the system's existing
layering, without changing the semantics of the paths already in production.

Raw request as received:
{{featureRequest}}

## Scope
- Service-layer behaviour required to satisfy the request.
- Any REST surface (request/response DTOs, status codes, validation) the request implies.
- Persistence or caching changes strictly needed to support the above.
- Unit and integration coverage for the new behaviour.

## Open Questions
{{openQuestions}}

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
