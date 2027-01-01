# Skill: Testing standards

## Stack
- JUnit 5, Mockito for unit tests, AssertJ for assertions, MockMvc for the web layer.
- A test class using `@Mock` or `@InjectMocks` **must** be annotated
  `@ExtendWith(MockitoExtension.class)`. Without it the mocks are never initialised, the class under
  test is constructed with null collaborators, and every test fails with a `NullPointerException`
  that looks like a bug in the production code rather than in the test.
- Unit tests for service logic with collaborators mocked. Integration tests (`@SpringBootTest`)
  for anything crossing the HTTP boundary or the persistence layer.
- Test classes are package-private, as are test methods. No `public` modifiers.

## Naming
- `methodOrBehaviour_condition_expectedOutcome`, or a sentence that reads as the behaviour:
  `isExpired_isTrueOnceTheExpiryHasPassed`, `createShortUrl_rejectsAnAliasAlreadyTaken`.
- The name must say what breaks if the test fails. `testCreate1` tells a future reader nothing.

## What a test must do
- Assert real behaviour of the code under test. **Enforced**: the TEST exit gate rejects output
  with no `@Test` methods, but it cannot tell a real assertion from a vacuous one — that is on you.
- One behaviour per test. Several assertions are fine when they describe one outcome; asserting
  three unrelated behaviours means three tests.
- Cover the happy path, each failure path, and the boundaries (empty, null, expired, at-limit).
- Never write a test that passes regardless of the implementation. If you cannot assert the
  behaviour, say so in Open Questions rather than asserting something trivially true.
- Never assert a bug. If the code under test looks wrong, raise it as an Open Question instead of
  encoding the wrong behaviour as the expectation.

## What a test must not do
- No `Thread.sleep`. Control time by injecting a `Clock` or asserting on the state transition,
  not by waiting for one.
- No mocking of value objects, records, or types you own that have no behaviour — construct them.
- No assertions on log output, and none on internal call order unless the ordering is the contract.
- No shared mutable state between tests. Each test sets up what it needs and makes no assumption
  about execution order.
- No test that depends on the machine, the wall clock's absolute value, or network access.

## Structure
- Arrange / act / assert, in that order, with the act being one line where possible.
- Build fixtures with plain constructors or small local helpers; a helper used by one test belongs
  in that test class, not a shared base class.
- Prefer a parameterised test (`@ParameterizedTest`) over three near-identical copies.

## Coverage
- Every new public service method gets at least one unit test and, if it is reachable over HTTP,
  one integration test asserting the status code and the response body.
- A bug fix gets a test that fails before the fix and passes after it.
