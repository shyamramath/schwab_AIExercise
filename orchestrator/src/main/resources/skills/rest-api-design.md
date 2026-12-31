# Skill: REST API design

## URLs
- Nouns, plural, lowercase, hyphenated: `/api/urls`, `/api/urls/{code}/analytics`.
- The path identifies a resource; the verb is the HTTP method. No `/api/getUrl`, no `/api/url/create`.
- Sub-resources nest one level at most. Beyond that, make it a top-level resource with a filter.

## Methods and status codes
| Situation | Response |
| --- | --- |
| Created a resource | `201` with the representation |
| Read succeeded | `200` |
| Accepted for async processing | `202` |
| Succeeded with nothing to return | `204` |
| Request body failed validation | `400` with a `ProblemDetail` |
| Resource does not exist | `404` |
| Conflicts with current state (duplicate alias, wrong state for the operation) | `409` |
| Resource existed but is gone (expired) | `410` |
| Rate limit exhausted | `429` |

- `GET` and `DELETE` are idempotent and must stay so. `GET` never mutates state — not even a
  counter, unless that counter is the documented purpose of the endpoint.
- A `POST` that a client may safely retry accepts an `Idempotency-Key` header and returns the
  original result for a repeat key.

## Request and response bodies
- Request and response types are separate records. Never accept an entity as a request body and
  never return one — that leaks the schema and couples the API to persistence.
- Validate with Jakarta Validation annotations on the request record (`@NotBlank`, `@Size`,
  `@Pattern`) and `@Valid` at the controller parameter. Do not hand-roll validation in the method.
- Field names are camelCase and stable. Renaming a field is a breaking change.
- Never return a bare string or a raw map as a success body; return a typed record.

## Errors
- One error shape for the whole API: `ProblemDetail`, populated by the `@RestControllerAdvice`.
- The `detail` says what the caller did wrong and what to do about it. It must not leak stack
  traces, SQL, internal class names, or whether a record exists when that itself is sensitive.
- Validation failures name the offending fields.

## Compatibility
- Additive changes only on an existing endpoint: new optional fields, new endpoints. Removing a
  field, renaming one, tightening validation, or changing a status code is breaking.
- An existing resource identifier must keep resolving. Do not change a primary key's meaning.
