# Toolbox cheat sheet: JUnit 5, AssertJ, Mockito, Awaitility, jqwik

Companion to [README.md](README.md). This is the "write it by hand on a whiteboard" reference: the
API calls you should be able to type without autocomplete, with the reason each one exists.
Versions assumed: Spring Boot 3.5.x dependency management (JUnit 5.12, AssertJ 3.27, Mockito 5.17,
Awaitility 4.2). Differences in newer versions are flagged.

---

## 1. JUnit 5 (Jupiter)

### Lifecycle

| Annotation | Runs | Typical use | Watch out |
|---|---|---|---|
| `@BeforeAll` (static) | once per class | start something expensive, load reference data | static state leaks between tests if mutable |
| `@BeforeEach` | before every test method | build the object under test, fresh fixtures | keep it short, or tests become unreadable |
| `@AfterEach` | after every test | cleanup of committed data, reset clocks | prefer unique ids over cleanup when you can |
| `@AfterAll` (static) | once per class | stop resources | |
| `@TestInstance(PER_CLASS)` | one instance for all methods | allows non-static `@BeforeAll`, used with Kotlin and some `@Nested` setups | shared instance fields = shared mutable state |

Default is **one new test-class instance per test method**. That is why instance fields are a safe
place for fixtures and why `@BeforeAll` must be static by default.

### Structure and naming

```java
@DisplayName("Order lifecycle")
class OrderStateMachineTest {
    @Nested @DisplayName("fills")
    class Fills {                      // inner (non-static) class: can see the outer fixtures
        @Test void an_overfill_is_rejected_and_the_original_order_is_untouched() { ... }
    }
}
```

`@Nested` groups tests by scenario or state; the report reads like a specification.
`@Tag("messaging")` lets CI select subsets (`-Dgroups=messaging`, `-DexcludedGroups=slow`).

### Parameterized tests: every source

| Source | Gives you | Use when |
|---|---|---|
| `@ValueSource(strings/ints/longs/...)` | one literal argument | one input varies, the expectation is a rule |
| `@NullSource`, `@EmptySource`, `@NullAndEmptySource` | `null` / `""` / empty collection | input validation |
| `@EnumSource(value = X.class, names = {...}, mode = INCLUDE/EXCLUDE/MATCH_ALL)` | enum constants | "every terminal state...", "every state except..." |
| `@CsvSource({...})` or `@CsvSource(textBlock = """...""")` | rows of strings converted to parameter types | small input-to-expected tables (the most readable) |
| `@CsvFileSource(resources = "/x.csv", numLinesToSkip = 1)` | rows from a classpath file | large tables, or tables owned by finance/ops |
| `@MethodSource("factory")` | `Stream<Arguments>` from a static method | typed objects (Money, Order), complex construction |
| `@FieldSource("field")` (JUnit 5.11+) | arguments from a static field | constant tables shared by tests |
| `@ArgumentsSource(Provider.class)` | custom `ArgumentsProvider` | reusable generators across classes |

Name the invocations: `@ParameterizedTest(name = "[{index}] {0} {1} -> {2}")`. Implicit conversion
turns `"HALF_EVEN"` into `RoundingMode.HALF_EVEN`, `"2026-03-02"` into `LocalDate`, etc.
Since JUnit 5.13 an `ArgumentsProvider` should override
`provideArguments(ParameterDeclarations, ExtensionContext)`; the single-argument form is deprecated.
See [FeeCalculatorTest](snippets/order-domain/src/test/java/com/acme/invest/order/domain/FeeCalculatorTest.java).

### Dynamic tests

```java
@TestFactory
Stream<DynamicTest> transition_matrix() {
    return Arrays.stream(OrderStatus.values())
        .map(s -> dynamicTest(s + " ...", () -> assertThat(...)));
}
```
Tests generated at runtime from data (a transition table, files in a folder). No `@BeforeEach` per
dynamic test (it runs once per factory), which is the main practical difference from parameterized tests.

### Assertions worth knowing in plain JUnit

- `assertAll(() -> ..., () -> ...)`: evaluates every assertion and reports all failures together.
- `assertThrows(X.class, () -> ...)` returns the exception for further checks.
- `@Timeout(value = 2, unit = SECONDS)`: fails a slow test. `assertTimeoutPreemptively` runs the code
  in **another thread**: anything relying on a `ThreadLocal` (Spring-managed transactions, security
  context, MDC) breaks inside it. Prefer `@Timeout` or plain `assertTimeout`.
- Global default: `junit.jupiter.execution.timeout.default = 30 s` in `junit-platform.properties`
  stops a hung test from blocking CI for an hour.

### JUnit 6 (Sept 2025) in one breath
Java 17 baseline, one version number for Platform/Jupiter/Vintage, FastCSV for `@CsvSource`, JSpecify
nullability, Vintage deprecated, JUnit 4 runner removed. Jupiter tests mostly migrate as a dependency
bump. Spring Boot 4 uses it.

---

## 2. AssertJ idioms

```java
assertThat(money).isEqualTo(Money.of("10.00", "EUR"));          // value object with proper equals
assertThat(amount).isEqualByComparingTo("10.00");               // BigDecimal by value, ignores scale
assertThat(list).extracting(Order::status).containsExactly(NEW, ROUTED);
assertThat(list).filteredOn(o -> o.side() == BUY).hasSize(2);
assertThat(records).singleElement().satisfies(r -> ...);        // exactly one, then check it
assertThat(order).returns(FILLED, Order::status)
                 .returns(NOW, Order::createdAt);               // property checks without getters chain
assertThat(event).isInstanceOfSatisfying(OrderPlaced.class, e -> ...); // sealed/polymorphic results
assertThat(optional).contains(expected);
assertThat(duration).isLessThan(Duration.ofMillis(500));
assertThatThrownBy(() -> ...).isInstanceOf(X.class).hasMessageContaining("...").hasCauseInstanceOf(Y.class);
assertThatIllegalArgumentException().isThrownBy(() -> ...).withMessageContaining("...");
assertThat(actual).usingRecursiveComparison().ignoringFields("id", "createdAt").isEqualTo(expected);
SoftAssertions.assertSoftly(s -> { s.assertThat(a)...; s.assertThat(b)...; }); // like assertAll
```

Rules of thumb:
- Always end a chain with an actual assertion: `assertThat(x);` alone asserts nothing (a classic
  vacuous test, common in generated code).
- Prefer the specific assertion (`hasSize(3)`) to the generic (`isEqualTo(3)` on `size()`): the
  failure message shows the collection.
- `usingRecursiveComparison` is convenient but can silently compare too little after a refactor:
  list ignored fields explicitly, never `ignoringAllOverriddenEquals` by habit.

---

## 3. Mockito

```java
@ExtendWith(MockitoExtension.class)           // strict stubs by default
class PlaceOrderServiceTest {
    @Mock CashReservationPort cash;
    @Captor ArgumentCaptor<OrderEvent> event;

    // stubbing
    given(cash.reserve("acc-1", "ord-1", Money.of("1501.50", "EUR"))).willReturn(true);  // BDD style
    when(quotes.latestQuote(any())).thenThrow(new PricingUnavailableException("down", null));
    when(ids.nextId()).thenReturn("ord-1", "ord-2");                 // consecutive calls
    when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));    // computed answer

    // verification
    then(events).should().publish(event.capture());                  // == verify(events).publish(...)
    then(cash).should(never()).reserve(any(), any(), any());
    then(quotes).shouldHaveNoInteractions();
    InOrder inOrder = inOrder(orders, events);
    inOrder.verify(orders).save(any());
    inOrder.verify(events).publish(any());
}
```

- **Matchers**: if one argument uses a matcher, all must (`eq("acc-1"), any()`). Prefer real values:
  they double as assertions.
- **ArgumentCaptor**: use it to assert on an object the unit *created* and passed out (an event, an
  entity). Do not capture just to re-assert what you stubbed.
- **Strictness**: `STRICT_STUBS` fails on unused stubs and on stubs called with different arguments
  (`PotentialStubbingProblem`). It catches tests that silently stopped exercising the code path. Use
  `lenient()` on a single stub only with a reason.
- **Spies** (`@Spy`, `spy(real)`): partial mocks of real objects. Mostly a smell in new code; useful
  in legacy code to cut one dependency.
- `verifyNoMoreInteractions` everywhere makes tests brittle (they fail on harmless refactorings);
  use it only where "nothing else happens" is the requirement (e.g. no second payment call).
- **Static/constructor mocking** (`mockStatic`) exists; needing it in new code means a missing
  seam (inject a `Clock`, an `IdGenerator`).
- **JDK 21+**: the inline mock maker self-attaches an agent and the JDK warns about dynamic agent
  loading; configure Mockito as `-javaagent` in Surefire (see [pom.xml](snippets/order-domain/pom.xml)).
- **Spring**: `@MockitoBean` / `@MockitoSpyBean` (Spring Framework 6.2+) replace Boot's `@MockBean` /
  `@SpyBean`, deprecated in Boot 3.4 and removed in Boot 4. Each distinct set of mocked beans is a
  distinct cached context: many variations = slow suites.

### When NOT to mock

| Don't mock | Use instead | Why |
|---|---|---|
| Value objects (`Money`, `Order`) | the real thing | they are cheap and deterministic; mocking them tests the mock |
| Pure functions (`FeeCalculator`) | the real thing | same |
| Types you don't own (`RestClient`, `KafkaTemplate`, `JdbcClient`) | WireMock, Testcontainers, or wrap them behind your own port and mock the port | a mock of a fluent third-party API encodes your *guess* of its behaviour |
| The database in a repository test | real PostgreSQL in a container | the SQL is the logic under test |
| Time and randomness | `Clock.fixed`, seeded/injected generators | these are fakes, not mocks: simpler and more honest |

---

## 4. Awaitility (asynchronous code)

```java
await().atMost(Duration.ofSeconds(20))            // ceiling, not a sleep: returns as soon as it passes
       .pollInterval(Duration.ofMillis(200))
       .untilAsserted(() -> assertThat(repo.find(id)).hasValueSatisfying(o -> ...));

await().until(() -> consumerLag() == 0);           // boolean condition
await().during(Duration.ofSeconds(3))              // must STAY true for 3 s: proves a negative
       .atMost(Duration.ofSeconds(5))
       .untilAsserted(() -> assertThat(filled()).isEqualByComparingTo("3"));
await().ignoreException(NoSuchElementException.class).until(...);
```

Never `Thread.sleep(5000)`: it is too long on a fast machine and too short on a loaded CI runner, so
it makes the suite both slow and flaky.

---

## 5. jqwik (property-based testing)

```java
@Property(tries = 2_000)                               // default 1000
void invariant(@ForAll("money") Money m, @ForAll @Size(max = 40) List<Command> cmds) { ... }

@Provide Arbitrary<Money> money() {
    return Combinators.combine(Arbitraries.longs().between(-1_000_000_000L, 1_000_000_000L),
                               Arbitraries.of("EUR", "JPY", "BHD").map(Currency::getInstance))
                      .as((minor, ccy) -> new Money(BigDecimal.valueOf(minor, ccy.getDefaultFractionDigits()), ccy));
}
// constraints: @IntRange, @BigRange(min = "0.01", max = "1000000"), @Scale(2), @Size, @NotEmpty, @Positive
// fluent: Arbitraries.bigDecimals().between(a, b).ofScale(2), .list().ofMinSize(1).ofMaxSize(12), .filter(...)
```

- On failure it **shrinks** to a minimal counter-example and prints the **seed**; re-run with that
  seed (`@Property(seed = "...")`) to reproduce.
- Status (checked Dec 2026): jqwik is in maintenance mode, 1.10.x needs JUnit Platform 1.14.4+, and
  since 1.10 its docs carry an "Anti-AI Usage Clause" (the project says it is not meant to be used by
  AI coding agents, and the test engine prints a line addressed to AI agents). Read the current
  user guide and decide deliberately; see the README section on property-based testing.
