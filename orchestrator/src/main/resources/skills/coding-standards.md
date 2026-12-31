# Skill: Coding standards

## Types
- DTOs and value objects are `record`s. Entities are classes (JPA requires a no-arg constructor).
- Prefer immutability: `final` fields, no setters unless a framework demands them. A JPA entity's
  setters exist for persistence, not as a general mutation API — expose intent-named methods
  (`markExpired()`) rather than `setStatus()` where the distinction matters.
- Return `List.copyOf(...)` or an unmodifiable view from accessors that expose a collection.
- Use `Optional` as a return type for "might not exist". Never as a parameter, never as a field.

## Naming
- Names say what a thing is, not what it technically is: `expiresAt`, not `dateField2`.
- Methods are verbs; booleans read as assertions (`isExpired()`, `hasExpiry()`).
- No abbreviations beyond ones already used in the codebase. No Hungarian notation, no `Impl`
  suffix unless there is a genuine second implementation.
- A test method name states the behaviour and the expectation, not the method under test.

## Methods and classes
- A method does one thing. If it needs a comment to separate its phases, it is two methods.
- Guard clauses over nested conditionals: validate and return early, keep the happy path unindented.
- No method longer than roughly 30 lines; no class that has grown past one clear responsibility.
- Fail fast on invalid state: throw from the constructor rather than allowing a half-built object.

## Null
- Do not return `null` from a method that returns a collection — return an empty one.
- Do not accept `null` as a meaningful parameter value; overload or use a distinct method instead.
- Validate inputs at the boundary (controller, public service method), then trust them inward.

## Comments
- Comment why, not what. Code states what it does; a comment explains the reason, the trade-off,
  or the non-obvious constraint that forced it.
- No commented-out code, no "TODO" without a concrete follow-up, no javadoc that restates the
  method signature in English.
- Public service methods and anything with non-obvious semantics get javadoc that says what a
  caller must know — including what it throws and when.

## Logging
- Use SLF4J with parameterised messages (`log.info("Applied {}", path)`), never string
  concatenation.
- Never log credentials, tokens, or personal data. **Enforced**: the `no-secrets-in-output` policy
  rule fails any stage whose output looks like it embeds a credential.
- Log at the level that matches the consequence: `warn` for a degraded path, `error` only for
  something that needs a human.

## Dependencies
- Do not introduce a new dependency unless the approved design calls for one. **Enforced**: the
  `dependency-allowlist` policy rule flags any new group outside the approved prefixes.
- Prefer the standard library and what the project already depends on.
