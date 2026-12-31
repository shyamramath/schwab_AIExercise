# Skill: Security

## Secrets
- No credential, API key, token, password, or private key in source, in configuration committed to
  the repository, or in a test fixture. Read them from the environment or injected configuration.
  **Enforced**: the `no-secrets-in-output` policy rule raises a high-severity violation on any
  stage output that looks like it embeds one, forcing human review.
- A placeholder in committed config is empty (`api-key: ""`), never a real-looking value.
- Never log a secret, a token, or a full authorization header — not even at debug level.

## Input
- Validate every value crossing the boundary: presence, length, format, range. Reject at the edge
  with a `400`; do not sanitise silently and proceed with something the caller did not ask for.
- Validate URLs that will be stored or redirected to: scheme must be `http` or `https`. An
  unvalidated redirect target is an open-redirect vulnerability.
- Bound anything unbounded — request body size, collection length, page size. An absent limit is a
  denial-of-service vector.
- Never interpolate caller input into a query, a path, a command, or a template.

## Paths and files
- A path derived from input must be resolved and then checked to be inside its permitted root.
  Checking the string before resolving it misses `../` and symlinks.
- Never write outside the directory the operation is scoped to.

## Output
- Error responses say what the caller did wrong, never how the system is built: no stack traces,
  no SQL, no internal class names, no file paths.
- Do not reveal whether a resource exists when existence is itself sensitive — return the same
  response for "not found" and "not yours".

## Data
- Log and store the minimum. If a field is not needed, do not collect it.
- Treat client IPs and user agents as personal data: do not log them in full without a reason, and
  do not retain them longer than the feature requires.

## Dependencies
- No new dependency without it being in the approved design. **Enforced**: the
  `dependency-allowlist` policy rule flags any group outside the approved prefixes.
- Prefer the platform over a library for anything security-relevant. Never hand-roll crypto,
  hashing, or token generation — use `java.security.SecureRandom` and the standard APIs.
