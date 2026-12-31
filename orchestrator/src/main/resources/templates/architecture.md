## Impacted Components
- `controller.UrlController` - hosts the new or changed REST surface, alongside the existing
  `create`, `getMetadata`, and `getAnalytics` handlers.
- `service.UrlService` - carries the behaviour change; it already owns code resolution, idempotency,
  and cache eviction, so the logic belongs here.
- `dto` - request and response records for the new surface.
- `repository.ShortUrlRepository` - any new derived query needed.

## Design
The change is additive to the existing three-layer structure (controller -> service -> repository).
New endpoints are added to the controller and delegate to new `@Transactional` service methods;
reads reuse the existing cache region so the hot path is unaffected. DTOs stay as validated Java
records, consistent with the existing request types. The primary key is unchanged, so existing rows
and links remain valid. Scenario class: {{scenarioTag}}.

## Risks & Trade-offs
- Adding behaviour to `UrlService` grows an already central class; the alternative - a separate
  collaborator - is cleaner but fragments the transaction boundary and cache eviction logic that
  currently lives in one place.
- Reusing the existing cache region means a write path that forgets to evict will serve stale
  reads; this is mitigated by keeping all writes inside the one service.
- The in-memory datasource means the feature's data does not survive restart, which is acceptable
  for this module but would need revisiting before production use.

## Open Questions
{{openQuestions}}

## Approval Note
This design is ready for human sign-off before implementation begins.
