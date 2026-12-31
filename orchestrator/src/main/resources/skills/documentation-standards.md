# Skill: Documentation standards

## Audience
- Write for two readers: someone calling the API who has never seen the code, and the engineer
  on call at 3am. Neither can read your mind, and neither wants prose.
- Never document intent as if it were behaviour. Document what the code in front of you does.

## Content
- Document only what is actually in the change. An endpoint that does not appear in the code must
  not appear in the documentation — an invented endpoint is worse than a missing one.
- Every endpoint: method, path, request shape, success status and body, and every error status it
  can return with what causes it.
- State the defaults. A field with an implicit default is the most common source of support
  questions.
- Call out anything that is not obvious from the signature: idempotency, rate limits, caching and
  its staleness window, pagination limits, whether an operation is destructive.

## Operational notes
- Name the configuration keys the change introduces or depends on, with their defaults.
- Say what breaks and how it surfaces: which status code a caller sees when a dependency is down,
  what the rate limiter returns when drained, what happens on restart if state is in memory.
- If the change needs a deployment step or a configuration change, say so explicitly. If it needs
  none, say that too — silence is ambiguous.

## Style
- Tables for anything enumerable (endpoints, status codes, configuration keys). Prose for the
  reasoning that cannot be tabulated.
- Present tense, active voice, second person for instructions.
- No marketing adjectives. "Returns 410 once the link expires" beats "elegantly handles expiry".
- Code and identifiers in backticks. Paths relative to the repository root.

## Changelog
- One bullet per user-visible change, written from the caller's perspective.
- Breaking changes are called out as breaking, at the top, with the migration path.
