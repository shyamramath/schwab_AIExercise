## Feature Documentation
This change extends the service in line with the approved design for the `{{scenarioTag}}` scenario.
It is additive: existing endpoints keep their current contracts, and existing short links continue
to resolve unchanged.

## API Reference
| Method | Path | Success | Errors |
| --- | --- | --- | --- |
| GET | `/api/urls/{code}/status` | `200` with link status | `404` when the code is unknown |

## Operational Notes
- Reads are served through the existing cache region; writes evict it.
- The endpoint is subject to the module's existing token-bucket rate limiter (`app.rate-limit.*`),
  returning `429` once the bucket is drained.
- No configuration changes are required to deploy this change.

## Changelog
- Added the link status response type and the endpoint that returns it.
- Added unit coverage for the expiry logic.

## Open Questions
{{openQuestions}}
