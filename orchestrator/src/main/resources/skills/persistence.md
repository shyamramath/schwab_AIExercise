# Skill: Persistence and schema change

## Entities
- An entity is a class with a protected no-arg constructor for JPA and a real constructor for
  application code. Never expose a public no-arg constructor that leaves the object invalid.
- Annotate the table and any column whose name or nullability matters. Set `nullable = false` on
  anything the application treats as required, so the database agrees with the code.
- Use `@Enumerated(EnumType.STRING)`. Never `ORDINAL` — reordering the enum silently corrupts data.
- Large text uses `@Lob`. Timestamps are `Instant`, stored in UTC, never `Date` or `Calendar`.
- Add an index for any column a repository filters or sorts on.

## Relationships
- Default to no relationship: store the foreign key and look it up. Add a mapping only when the
  object graph is genuinely needed.
- When one is needed, make it unidirectional and `FetchType.LAZY`. `EAGER` on a collection is how
  a single read becomes a table scan.
- Never cascade `REMOVE` across an aggregate boundary.

## Queries
- Prefer derived query methods. Name them for the behaviour: `findByCodeAndExpiresAtAfter`.
- Anything returning more than a bounded set takes a `Pageable`. No unbounded `findAll()` on a
  table that grows.
- Never build a query by string concatenation of user input.
- Beware N+1: a loop that queries per element is a bug, not a style preference. Fetch once.

## Schema change
- **Additive only.** New tables, new nullable columns, new indexes. A new column on an existing
  table must be nullable or have a default — existing rows have to remain valid.
- Never drop a table or column, never truncate, never rename in place. To remove something: stop
  writing it, ship, then remove it in a later change once nothing reads it.
  **Enforced**: the `no-destructive-schema-change-without-approval` policy rule raises a
  high-severity violation on any destructive operation, forcing human review before it can proceed.
- A change that rewrites existing rows must be idempotent and safe to run twice.
- State the migration's effect explicitly in the Migration Notes section, including whether it is
  additive and whether any data could be lost.

## Transactions and consistency
- One transaction per unit of work, opened at the service boundary.
- Do not rely on reading your own uncommitted write from another connection.
- A read that must not see a half-applied change belongs inside the same transaction as the write,
  or behind an explicit state flag.
