# 13 - Testing strategy: delivering high-quality software

Spring Boot, event-driven microservices, money. How to decide what to test, at which level, with
which tool, and how to make the result fast, trustworthy and cheap to maintain.

## What you must be able to say

1. Tests exist to let us change the system fast without breaking money, orders or trust; the
   strategy follows **risk**, not a shape. For event-driven services I use a "honeycomb": a strong
   core of integration tests per service against real infrastructure (Testcontainers), fast pure
   unit tests for the domain, contracts between services, and a very thin end-to-end layer.
2. I mock only the ports to other processes and things I own; values, pure logic, time (`Clock`) and
   the database are never mocked. Over-mocking produces tests that pass while production breaks.
3. Money and state machines get **property-based tests** for their invariants (allocation never
   loses a cent; a terminal order never moves); concurrency gets a **real multi-threaded test against
   the real database** that proves no double spend.
4. Coverage is a floor and a map of what is *not* tested, never a target; mutation testing (PIT)
   tells me whether the tests would actually catch a bug. Flaky tests are bugs, fixed or quarantined
   within days.
5. The pipeline goes from cheap to expensive: unit + architecture rules, then containers, contracts
   and schema compatibility, then deploy-once/promote with smoke tests, canaries and synthetic
   checks in production. Every gate fails the build; nothing is "advisory".

---

## Contents

1. [Strategy](#1-strategy)
2. [Unit tests](#2-unit-tests)
3. [Integration tests](#3-integration-tests)
4. [Contract tests](#4-contract-tests)
5. [End-to-end and non-functional testing](#5-end-to-end-and-non-functional-testing)
6. [TDD, BDD, test data, naming, legacy code](#6-tdd-bdd-test-data-naming-legacy-code)
7. [Testing AI-generated code](#7-testing-ai-generated-code)
8. [CI pipeline and quality gates](#8-ci-pipeline-and-quality-gates)
9. [Version notes: Boot 3.5 vs Boot 4, JUnit 6, Testcontainers 2](#9-version-notes)
10. [Common mistakes / red flags](#10-common-mistakes--red-flags)
11. [Interview questions](#11-interview-questions)
12. [Explain it in 60 seconds](#12-explain-it-in-60-seconds)

API quick reference: [toolbox-cheatsheet.md](toolbox-cheatsheet.md).

### Snippet map (Acme Invest)

| Topic | File |
|---|---|
| Domain under test: `Money`, `Order` state machine, `FeeCalculator` | [order-domain/src/main](snippets/order-domain/src/main/java/com/acme/invest/order/domain) |
| Money unit tests (nested, parameterized, `assertAll`, AssertJ) | [MoneyTest](snippets/order-domain/src/test/java/com/acme/invest/order/domain/MoneyTest.java) |
| Order state machine (nested, `@EnumSource`, dynamic tests, fixed `Clock`) | [OrderStateMachineTest](snippets/order-domain/src/test/java/com/acme/invest/order/domain/OrderStateMachineTest.java) |
| Every parameter source, lifecycle, `@Timeout` | [FeeCalculatorTest](snippets/order-domain/src/test/java/com/acme/invest/order/domain/FeeCalculatorTest.java) + [CSV](snippets/order-domain/src/test/resources/fees/commission-cases.csv) |
| Property tests (jqwik): allocation, lifecycle invariants | [MoneyAllocationProperties](snippets/order-domain/src/test/java/com/acme/invest/order/domain/MoneyAllocationProperties.java), [OrderLifecycleProperties](snippets/order-domain/src/test/java/com/acme/invest/order/domain/OrderLifecycleProperties.java) |
| Mockito service test with `ArgumentCaptor`, strict stubs, `InOrder` | [PlaceOrderServiceTest](snippets/order-domain/src/test/java/com/acme/invest/order/application/PlaceOrderServiceTest.java) (code under test: [PlaceOrderService](snippets/order-domain/src/main/java/com/acme/invest/order/application/PlaceOrderService.java)) |
| Test data builder + object mother | [OrderBuilder](snippets/order-domain/src/test/java/com/acme/invest/order/testdata/OrderBuilder.java), [Orders](snippets/order-domain/src/test/java/com/acme/invest/order/testdata/Orders.java) |
| ArchUnit rules | [ArchitectureRulesTest](snippets/order-domain/src/test/java/com/acme/invest/order/architecture/ArchitectureRulesTest.java) |
| Build: JaCoCo floor, PIT profile, Mockito agent | [order-domain/pom.xml](snippets/order-domain/pom.xml) |
| Testcontainers `@ServiceConnection` configs | [PostgresContainerConfig](snippets/order-service/src/test/java/com/acme/invest/order/testsupport/PostgresContainerConfig.java), [KafkaContainerConfig](snippets/order-service/src/test/java/com/acme/invest/order/testsupport/KafkaContainerConfig.java) |
| `@WebMvcTest` | [OrderControllerWebMvcTest](snippets/order-service/src/test/java/com/acme/invest/order/adapter/web/OrderControllerWebMvcTest.java) |
| `@DataJpaTest` + PostgreSQL container, optimistic locking | [OrderJpaRepositoryTest](snippets/order-service/src/test/java/com/acme/invest/order/adapter/persistence/OrderJpaRepositoryTest.java) |
| Kafka producer + idempotent consumer with Awaitility | [OrderKafkaIntegrationIT](snippets/order-service/src/test/java/com/acme/invest/order/adapter/kafka/OrderKafkaIntegrationIT.java) |
| Concurrency: no double spend on cash reservation | [CashReservationConcurrencyIT](snippets/portfolio-service/src/test/java/com/acme/invest/portfolio/cash/CashReservationConcurrencyIT.java) + [CashReservationService](snippets/portfolio-service/src/main/java/com/acme/invest/portfolio/cash/CashReservationService.java) |
| WireMock for outbound HTTP (timeouts, faults) | [PricingClientWireMockTest](snippets/order-service/src/test/java/com/acme/invest/order/adapter/pricing/PricingClientWireMockTest.java) |
| Pact consumer: REST and Kafka event | [PricingClientPactTest](snippets/order-service/src/test/java/com/acme/invest/order/contract/PricingClientPactTest.java), [ExecutionEventsPactTest](snippets/order-service/src/test/java/com/acme/invest/order/contract/ExecutionEventsPactTest.java) |
| Flyway migration tests | [FlywayMigrationIT](snippets/order-service/src/test/java/com/acme/invest/order/migration/FlywayMigrationIT.java) + [migrations](snippets/order-service/src/main/resources/db/migration) |
| LocalStack (S3) | [TradeConfirmationArchiveIT](snippets/order-service/src/test/java/com/acme/invest/order/adapter/archive/TradeConfirmationArchiveIT.java) |
| k6 load test | [place-order-load.js](snippets/performance/place-order-load.js) |
| CI workflow with stages | [order-service-ci.yaml](snippets/ci/.github/workflows/order-service-ci.yaml), [Surefire/Failsafe/schema fragment](snippets/build/quality-plugins-fragment.xml) |

How these were checked: the domain and application main code (`order-domain/src/main`) was compiled
with JDK 21 and every expected value used in the unit and property tests was executed against it
with a throw-away harness (including 200 000 random allocation cases and 100 000 random lifecycle
sequences). The test code itself could not be compiled here (no access to Maven Central from the
sandbox), so library APIs were checked against the official docs and sources instead. Spring
snippets target Spring Boot 3.5.x as the brief requires; see section 9 for Boot 4.

---

## 1. Strategy

### 1.1 What "quality" means for a broker

A test strategy is a portfolio decision: spend testing effort where a defect is likely *and*
expensive. In a retail broker the expensive failures are specific:

| Risk | Example at Acme Invest | Where it is caught |
|---|---|---|
| Wrong money | rounding fee 0.005 the wrong way on millions of trades; `double` creeping in | unit + property tests on `Money`/fees, ArchUnit rule banning `double` |
| Illegal state | a CANCELLED order receives a fill and becomes FILLED | state-machine unit + property tests, DB constraints |
| Double processing | a redelivered Kafka fill applied twice; a retried POST placing two orders | idempotency integration tests (real Kafka + DB), API idempotency-key tests |
| Race conditions | two orders both reserve the last 1 000 EUR | concurrency test against real PostgreSQL |
| Integration drift | pricing-service renames `ask`; execution-service changes a field type | consumer-driven contracts, schema-registry compatibility check |
| Schema/migration | backfill forgets rows created by the previous release | migration tests on real PostgreSQL |
| Latency/capacity | market open spike, consumer lag grows to minutes | load tests with SLO thresholds, lag monitoring |
| Resilience | slow pricing-service blocks all order threads | timeout tests (WireMock delays), chaos experiments |
| Security | user A reads user B's orders (IDOR); vulnerable dependency | authz tests, SAST/SCA/DAST in the pipeline |

### 1.2 Pyramid, honeycomb, trophy

```mermaid
flowchart TB
    subgraph Pyramid["Classic pyramid (monolith era)"]
        direction TB
        P1["E2E / UI - few"] --> P2["Integration - some"] --> P3["Unit - many"]
    end
    subgraph Honeycomb["Honeycomb (microservices)"]
        direction TB
        H1["Integrated (cross-service E2E) - very few"] --> H2["Integration per service - MOST<br/>real DB, real Kafka, HTTP stubs, contracts"] --> H3["Implementation detail (unit) - focused on real logic"]
    end
```

- **Pyramid** (many unit, fewer integration, few E2E): right when most logic lives in-process and
  integration tests are slow and brittle. Its weak spot in microservices: a service that is mostly
  "receive event, validate, persist, publish" has little pure logic. Thousands of mock-heavy unit
  tests of its glue code verify the mocks, not the behaviour.
- **Honeycomb** (Spotify's term): most tests exercise one service through its real edges (HTTP in,
  Kafka in/out, real DB) with neighbours replaced by stubs/contracts. Unit tests where there is real
  logic; integrated cross-service tests kept to a minimum.
- **Trophy** (frontend world): static analysis at the base, integration tests as the biggest layer.
  Same idea, plus the reminder that the compiler, linters and ArchUnit are the cheapest tests.

**My position:** the shapes are heuristics, not targets. For Acme Invest:
- `order-domain` (state machine, money, fees): pyramid. Hundreds of millisecond-fast unit and
  property tests, because that is where the business rules are.
- `order-service` adapters and wiring: honeycomb. Slices and Testcontainers tests are the main
  safety net, because the bugs live in serialization, SQL, transactions, configuration.
- Between services: contracts and schema checks instead of a shared E2E environment.
- Across the whole system: a handful of journeys in staging, plus synthetic checks in production.

Testcontainers changed the economics: a real PostgreSQL + Kafka integration test now costs seconds
(after the container start, which is shared), so "integration tests are too slow" is much less true
than when the pyramid was drawn.

### 1.3 What to test at which level

| Concern | Level | Tool | Why there |
|---|---|---|---|
| Fee/rounding rules, Money arithmetic, allocation | unit + property | JUnit, AssertJ, jqwik | pure logic, huge input space, ms per test |
| Order state transitions | unit + property | JUnit `@TestFactory`, jqwik | exhaustive matrix is cheap |
| Use-case orchestration (reserve -> save -> publish) | unit with mocked ports | Mockito | verifies decisions and outgoing messages |
| JSON mapping, validation, status codes, error bodies | web slice | `@WebMvcTest` | needs Spring MVC, not the DB |
| SQL, constraints, locking, Flyway | persistence slice / IT | `@DataJpaTest` + PostgreSQL container | the DB *is* the logic; H2 lies |
| Kafka serialization, listener config, idempotency, retries/DLT | IT | `@SpringBootTest` + Kafka container + Awaitility | only exists at runtime |
| Outbound HTTP: timeouts, 4xx/5xx mapping, faults | component | WireMock | real client, controlled server |
| Compatibility with other teams' services | contract | Pact / Spring Cloud Contract, Schema Registry | fast, independent deploys |
| Layering, banned APIs | architecture | ArchUnit | turns review comments into build failures |
| Business journeys across services | E2E (few) | API-level tests in staging | the only proof the pieces fit, but slow and flaky |
| Latency, throughput, saturation | performance | k6 / Gatling | needs production-like environment |
| Behaviour under failure | resilience/chaos | WireMock faults, Toxiproxy, AWS FIS, game days | hypotheses about degradation |
| Real production health | testing in production | canaries, synthetic transactions, flags | the only environment that is truly production |

### 1.4 Cost and feedback trade-offs

| Level | Feedback time | Fidelity | Flakiness risk | Diagnosis when red | Maintenance |
|---|---|---|---|---|---|
| Unit | ms | low for wiring, high for logic | very low | pinpoints the line | low if testing behaviour, high if testing implementation |
| Slice (`@WebMvcTest`) | ~1-3 s (context) | medium | low | good | low |
| Integration (Testcontainers) | seconds per test after startup | high | medium (async, shared state) | good with logs | medium |
| Contract | seconds | high for the interface only | low | very good (names the interaction) | medium (needs a broker and discipline) |
| E2E in shared env | minutes | highest | high (data, environment, timing) | poor | high |
| Production checks | continuous | real | depends on design | needs good observability | medium |

The goal is the **cheapest test that would catch the bug**. A bug in rounding caught by an E2E test
is a strategy failure even though the test "worked".

### 1.5 Test doubles

Gerard Meszaros' vocabulary, applied to `PlaceOrderService`:

| Double | What it does | Acme example | When |
|---|---|---|---|
| **Dummy** | passed but never used | a `null` limit price for a MARKET order, or an unused `OrderEventPublisher` in a validation-only test | satisfy a signature |
| **Stub** | returns canned answers, no assertions on it | `quotes.latestQuote(..)` returns a fixed quote | control indirect *inputs* |
| **Fake** | a working, simplified implementation | `OrderIdGenerator ids = () -> "ord-1"`, `Clock.fixed(...)`, an in-memory `OrderRepository` | logic that is simple to reimplement honestly |
| **Mock** | pre-programmed with expectations, verified | `then(events).should().publish(captor.capture())` | verify indirect *outputs* (commands sent out) |
| **Spy** | wraps a real object and records/overrides calls | `spy(realPricingClient)` in legacy code | partial replacement, mostly legacy |

Mockito's `@Mock` objects play stub or mock depending on how you use them: stub the queries, verify
the commands. **Do not verify a stubbed query** (`verify(quotes).latestQuote(..)` after stubbing it):
the result already proves it was called, and the extra verification only couples the test to the
implementation.

**Over-mocking** symptoms: every collaborator mocked including values; tests mirror the
implementation line by line (`when A then B then verify C`); refactorings that keep behaviour break
dozens of tests; bugs at the seams (SQL, JSON, config) never caught. Cures: mock only across process
boundaries and owned ports; use real values and fakes; push logic into the domain where it is testable
without doubles; add integration tests for the seams.

Classicist (Detroit) vs mockist (London) TDD: classicists use real objects and assert on state;
mockists design by specifying interactions with mocked roles. I lean classicist in the domain (state
and values) and mockist at the application layer's ports, where "which commands go out" *is* the
behaviour.

### 1.6 Flaky tests: causes and cures

A flaky test passes and fails with the same code. Its real cost is not the rerun: it is that people
stop believing red builds, and then real failures get merged.

| Cause | Typical symptom | Cure |
|---|---|---|
| `Thread.sleep` / fixed waits for async work | fails under CI load | Awaitility with a ceiling; wait for an observable condition |
| Shared mutable state between tests (static fields, same DB rows, same Kafka group) | fails only in a certain order or in parallel | unique ids per test (UUIDs), per-test consumer groups, no static mutable fixtures |
| Time (`Instant.now()`, midnight, DST, month end) | fails at 23:59 or on the 31st | inject `Clock`; ArchUnit ban on `now()` |
| Randomness without seed | rare unreproducible failures | seeded generators; property tests print the seed |
| Unordered collections / parallel streams | assertion on order of a `HashMap` | `containsExactlyInAnyOrder`, or sort deliberately |
| Ports and external resources | "address already in use" | dynamic ports (WireMock `dynamicPort()`, Testcontainers mapped ports) |
| Real external services (sandbox APIs) | fails when the third party is down | WireMock/contracts in CI; real sandbox only in a separate, non-blocking job |
| Tight timeouts | fails on slow runners | generous ceilings for correctness tests; measure performance in performance tests |
| Test pollution of Spring context (`@DirtiesContext` missing, or overused) | fails depending on which context was cached | keep contexts stateless; avoid modifying beans; minimise context variations |
| Async infrastructure not ready (topic not created, consumer not assigned) | first test of the suite fails | `auto.offset.reset=earliest`, wait for assignment, create topics explicitly |

Process: detect (record reruns: Surefire/Failsafe `rerunFailingTestsCount` reports "flaky" tests),
quarantine with an owner and a deadline (a tag excluded from the blocking gate), fix the root cause,
delete tests nobody will fix. Never "just rerun until green" as a policy.

### 1.7 Coverage as a signal, not a target

- Coverage tells you what code was **executed**, not what was **checked**. A test with no assertions
  gives 100% line coverage.
- As a target it gets gamed (Goodhart's law): tests of getters, assertion-free tests, generated tests
  that call everything and assert nothing.
- Useful uses: (1) find untested **risky** code (an uncovered branch in fee rounding is alarming; an
  uncovered `toString` is not), (2) a **floor** that stops coverage from collapsing (the
  [pom](snippets/order-domain/pom.xml) sets 80% branch coverage on the domain module), (3) review
  diffs: "new code with zero coverage" is a good PR conversation starter.
- Prefer **branch** coverage to line coverage, and set different expectations per module: the domain
  module should be very high; generated DTOs and configuration classes do not matter.

### 1.8 Mutation testing (PIT)

PIT changes the bytecode in small ways (a **mutant**: `>` becomes `>=`, `+` becomes `-`, a return value
becomes `null`/`0`, a void call is removed, a condition is negated) and reruns the tests that cover
that line. If some test fails, the mutant is **killed**; if all pass, it **survived**, which means
no test would notice that bug.

Example on Acme code: in `Order.applyFill`, mutate `newFilled.compareTo(quantity) > 0` to `>= 0`. A
suite that never fills an order *exactly* to its quantity lets this mutant survive, and it would
reject every complete fill in production. `a_fill_that_completes_the_quantity_makes_the_order_filled`
kills it.

Practicalities:
- It is slow (tests x mutants). Run it on the domain module, not on adapters; on main/nightly, or
  incrementally on changed code (`scmMutationCoverage`, or `withHistory` to reuse previous results).
- Use the `mutationThreshold` as a floor (75% in the [pom](snippets/order-domain/pom.xml)), and read
  the surviving mutants: some are **equivalent mutants** (the change does not alter behaviour) and
  cannot be killed.
- It is the best tool to evaluate a test suite written by someone else, including an AI assistant.

### 1.9 Testing in production

Pre-production environments never match production data, traffic or integrations exactly. So part
of verification happens in production, safely:

- **Canary releases**: the new version takes 1-5% of traffic; automated analysis compares error
  rate, latency and business metrics (orders accepted/rejected ratio, fills processed) with the
  baseline and rolls back automatically. On AWS: weighted target groups, CodeDeploy, or a service mesh
  or Argo Rollouts on Kubernetes.
- **Synthetic checks**: scripted transactions every minute from outside (place and cancel a limit
  order far from the market on a dedicated **synthetic account**). In a regulated broker the
  synthetic accounts must be clearly flagged, excluded from client reporting, regulatory reporting
  and fee billing, and agreed with compliance; otherwise "testing in production" becomes a reporting
  incident.
- **Feature flags**: deploy dark, enable for internal users, then a percentage, with a kill switch.
  Test both flag states in CI; remove stale flags (each flag doubles a code path).
- **Shadow traffic / dark launches**: duplicate real requests to the new version and compare
  results without returning them. Careful with side effects: a shadowed order must never be routed
  to the market.
- **Observability as the oracle**: SLO-based alerts, consumer-lag alerts and reconciliation jobs
  (positions vs execution reports, cash vs ledger) are tests that run continuously on real data. See
  the monitoring chapter.

---

## 2. Unit tests

### 2.1 What a good unit test looks like

- Tests **behaviour through a public API**, not private methods or call order inside the class.
- Is **fast** (ms), **isolated** (no order dependency), **repeatable** (no clock, network, random
  without seed), **self-validating** (assertions, no log reading), and written close to the code
  change (the FIRST properties).
- Has one reason to fail. Several assertions are fine when they describe one behaviour (use
  `assertAll` or soft assertions so you see all failures).
- Reads as given / when / then, with test data that shows only what matters (builders).

### 2.2 JUnit 5 in practice

All examples are in the `order-domain` tests; the API table is in
[toolbox-cheatsheet.md](toolbox-cheatsheet.md#1-junit-5-jupiter).

- **Lifecycle**: a new instance per test method by default, so instance fields are fresh fixtures;
  `@BeforeAll` (static) for expensive shared, immutable setup. `FeeCalculatorTest` loads fee schedules
  once and builds a new calculator per test.
- **`@Nested`**: group by state or scenario ("fills", "terminal states"). The report becomes a
  readable specification.
- **Parameterized**: `@CsvSource` text block for input/expected tables with comments
  (`FeeCalculatorTest` shows HALF_EVEN cases: 10.025 -> 10.02, 10.035 -> 10.04); `@EnumSource` with
  `INCLUDE`/`EXCLUDE` for "every terminal state"; `@MethodSource` when arguments are objects;
  `@NullAndEmptySource` + `@ValueSource` for invalid inputs; `@CsvFileSource` for tables finance can
  own; `@ArgumentsSource` for reusable providers.
- **Dynamic tests** (`@TestFactory`): `OrderStateMachineTest` generates the full 7 states x 6 actions
  matrix from the transition table, one named test per cell.
- **`assertAll`** reports every failed property at once.
- **Timeouts**: `@Timeout` as a guard against accidental quadratic algorithms or blocking calls, with
  generous budgets; plus a global default timeout so a hung test cannot block CI.

### 2.3 Mockito: the service test

[PlaceOrderServiceTest](snippets/order-domain/src/test/java/com/acme/invest/order/application/PlaceOrderServiceTest.java)
shows the pattern I defend in interviews:

- Mocks: `OrderRepository`, `OrderEventPublisher`, `QuoteProvider`, `CashReservationPort`, which are the
  ports to other processes.
- Real: `FeeCalculator`, `Money`, `Order`. Fakes: `Clock.fixed`, a lambda id generator.
- Stubs use **exact arguments** (`reserve("acc-1", "ord-1", Money.of("1501.50", "EUR"))`), so the stub
  itself asserts the computed reservation (1 500.00 notional + 1.50 commission). With strict stubs, a
  wrong amount fails with `PotentialStubbingProblem` instead of silently returning `false`.
- `ArgumentCaptor` checks the **event contract** that leaves the service (`OrderPlaced` fields), which
  is what downstream services depend on.
- `InOrder` checks save-before-publish, which matters if publishing goes through an outbox in the
  same transaction.
- `shouldHaveNoInteractions` checks a real requirement: a LIMIT order must not depend on
  pricing-service being up; a SELL must not touch cash.

### 2.4 Testing time

`Instant.now()` inside business code makes tests either impossible ("quote is 6 seconds old") or
flaky ("createdAt is within 1 second of now"). Inject `java.time.Clock`:

- `Clock.fixed(instant, ZoneOffset.UTC)` for exact assertions (`createdAt == NOW`).
- `Clock.offset(base, duration)` to move time between steps, or a small mutable test clock when a
  test needs to advance time repeatedly (TTL, expiry of DAY orders, market-hours rules).
- Test the boundaries: exactly 5 s old vs 5 s + 1 ns, 23:59:59 vs 00:00 in the exchange's time zone,
  DST transitions, month/quarter ends (fee periods), leap days.
- Enforce it: the ArchUnit rule `time_comes_from_an_injected_clock` bans `Instant.now()`,
  `LocalDate.now()` and friends.

Also inject other sources of non-determinism: id generators, random numbers (seeded), and anything
reading environment variables.

### 2.5 Testing BigDecimal and Money

- `new BigDecimal("10.0").equals(new BigDecimal("10.00"))` is **false** (scale is part of equality);
  `compareTo` is 0. In tests use AssertJ's `isEqualByComparingTo("10.00")`, or a value type that
  normalises scale (our `Money` does, so its record `equals` is safe).
- Never construct from `double` (`new BigDecimal(0.1)` is 0.1000000000000000055511151231257827...).
  Use strings or `BigDecimal.valueOf`.
- Test rounding **explicitly** with the mode you claim: HALF_EVEN for fees (no upward bias across
  millions of trades), UP for reservations (never under-reserve), UNNECESSARY where rounding would be
  a bug (`Money`'s constructor refuses 10.001 EUR).
- Test currencies with different minor units: EUR/USD (2), JPY (0), BHD/KWD (3). Hard-coding 2
  decimals is a classic multi-currency bug.
- Test negative amounts (refunds, corrections), zero, and very large values.
- Never mix currencies silently: `CurrencyMismatchException` is tested explicitly.
- **Allocation** (splitting an amount by ratios: a block fill across client accounts, a fee across
  legs) must never lose or invent a cent. That is a property, which leads to the next section.

### 2.6 Property-based testing

Example-based tests check the cases you thought of. Property-based tests state a rule that must hold
for **all** inputs, generate hundreds or thousands of inputs (including edge cases: 0, -1, max,
empty lists), and on failure **shrink** to a minimal counter-example with a reproducible seed.

Good properties in a broker:
- **Conservation**: `sum(allocate(amount, ratios)) == amount`.
- **Fairness/bounds**: each share is the floor or ceiling of its exact proportional value; a zero
  ratio gets zero.
- **Round trip**: `deserialize(serialize(event)) == event`; `fromMinorUnits(toMinorUnits(m)) == m`.
- **State-machine invariants**: for any sequence of commands, a terminal order never changes,
  `filled <= quantity`, `filled` never decreases, `status == FILLED` iff `filled == quantity`, and
  every refusal is justified by the transition table.
- **Oracle/model**: an optimised implementation agrees with a simple, obviously correct one.

See [MoneyAllocationProperties](snippets/order-domain/src/test/java/com/acme/invest/order/domain/MoneyAllocationProperties.java)
and [OrderLifecycleProperties](snippets/order-domain/src/test/java/com/acme/invest/order/domain/OrderLifecycleProperties.java).

A real example from writing this chapter: the first version of `Money.allocate` handed leftover cents
round-robin to the first positive ratios. Every example test passed. Running the fairness property
over 200 000 random cases failed immediately: when a share's exact value is already an integer,
round-robin can still give it an extra cent, so it ends up a full unit away from its fair value. The
fix was the largest-remainder method. That is the value of properties: they find the case nobody
thought to write.

Writing properties well:
- Generate **valid** inputs by construction (build `Money` from minor units and the currency's scale)
  rather than filtering most generated values away.
- Avoid restating the implementation in the assertion; check a consequence (sum, bounds) or compare
  with a simpler model.
- Watch for vacuous properties: an assertion that cannot fail (asserting an immutable object
  "did not change") is noise; the lifecycle property in this directory checks the *reason* for each
  refusal instead.

**About jqwik specifically** (checked December 2026, re-check before adopting): it is the main
JUnit 5 property-testing engine; the project states it is in maintenance mode (bug fixes and
dependency updates); 1.10.x requires JUnit Platform 1.14.4 or later (Boot 3.5 manages 5.12, so you
override the JUnit version); and since 1.10 its documentation includes an "Anti-AI Usage Clause" that
says the library is not meant to be used by AI coding agents, and the engine prints a message
addressed to AI agents on every run. If your team develops with AI agents running the build, discuss
that with the team before adopting it. Alternatives: JUnit 5 parameterized tests with a seeded
generator (no shrinking), or other property libraries; check their status at the time.

### 2.7 Architecture tests (ArchUnit)

[ArchitectureRulesTest](snippets/order-domain/src/test/java/com/acme/invest/order/architecture/ArchitectureRulesTest.java)
turns recurring review comments into failing tests:

- Layering: adapters -> application -> domain, never backwards.
- Domain has no Spring/JPA/Kafka/Jackson imports (it stays testable with plain JUnit).
- No `double`/`float` fields anywhere (money and prices are `BigDecimal`).
- No `Instant.now()` etc. (time comes from `Clock`).
- No `BigDecimal.equals` calls (scale-sensitive).
- No cycles between modules, no field injection, no `System.out`.

These are cheap, run with the unit tests, and are especially valuable when much code is generated:
an assistant will copy whatever pattern it saw last, and a rule catches it in seconds.

---

## 3. Integration tests

### 3.1 Spring test slices and the context cache

| Annotation | Loads | Use for |
|---|---|---|
| `@WebMvcTest(Controller.class)` | MVC infrastructure, the controller, advice, converters, validation | JSON, validation, status codes, headers, problem details |
| `@DataJpaTest` | JPA, repositories, Flyway/Liquibase, `TestEntityManager`; each test rolled back | queries, mappings, constraints, locking |
| `@JdbcTest` / `@DataJdbcTest` | `JdbcTemplate`/`JdbcClient` or Spring Data JDBC | SQL-first adapters |
| `@JsonTest` | Jackson config, `JacksonTester` | event and DTO serialization formats |
| `@RestClientTest` | `RestClient`/`RestTemplate` builder + `MockRestServiceServer` | simple client mapping (WireMock is better for faults) |
| `@SpringBootTest` | everything | wiring, Kafka listeners, transactions across components |

Why slices: a smaller context starts faster and fails with clearer errors. Why few variations: Spring
**caches contexts** by their configuration (classes, properties, profiles, mocked beans). Every
distinct combination of `@MockitoBean`s or `properties` is a new context with its own startup (and
its own containers, if they are beans). A suite with 40 context variations is slow because of that,
not because of the tests. Practices: a few shared base configurations, mock the same set of ports in
all `@SpringBootTest`s, avoid `@DirtiesContext`.

[OrderControllerWebMvcTest](snippets/order-service/src/test/java/com/acme/invest/order/adapter/web/OrderControllerWebMvcTest.java)
covers 201 + Location, precise decimal mapping into the command (captured), 422 problem details for
business rejections, 400 for invalid payload or missing `Idempotency-Key`, and that invalid requests
never reach the use case.

### 3.2 Testcontainers

- Real PostgreSQL, Kafka, LocalStack in Docker, started from the test. H2 or an embedded broker
  differ from production in exactly the places bugs hide (SQL dialect, locking, numeric types,
  `ON CONFLICT`, transactional semantics, broker configuration).
- **`@ServiceConnection`** (Boot 3.1+): declare the container as a `@Bean` (or a static `@Container`
  field) and Boot creates the connection details (`JdbcConnectionDetails`, `KafkaConnectionDetails`)
  from it. No more `@DynamicPropertySource` boilerplate for supported containers. Boot 3.5 supports
  `org.testcontainers.containers.PostgreSQLContainer` and `org.testcontainers.kafka.KafkaContainer`
  / `ConfluentKafkaContainer`, among others; LocalStack is not in Boot's list (Spring Cloud AWS has a
  `spring-cloud-aws-testcontainers` module for that, or use `@DynamicPropertySource`).
- **Lifecycle**: container `@Bean`s live as long as the cached context, so one container serves every
  test class that shares the context. Static `@Container` fields with `@Testcontainers` live per test
  class. A static "singleton container" in an abstract base class lives for the JVM.
- **Reuse** (`withReuse(true)` + `testcontainers.reuse.enable=true` in `~/.testcontainers.properties`)
  keeps containers alive between local runs: a big win for the inner loop. Keep it off in CI, where
  each build should start clean (it is off unless that file enables it).
- **Pin image tags** to what production runs (`postgres:16-alpine`, not `latest`).
- **Isolation**: containers are shared, so tests must not depend on a clean database. Use unique ids
  per test; clean up only what a test commits outside a rolled-back transaction.
- **CI**: needs a Docker daemon (GitHub-hosted Ubuntu runners have one) or a remote/cloud Docker. Ryuk
  (a sidecar) removes containers when the JVM dies.
- Split container configs (`PostgresContainerConfig`, `KafkaContainerConfig`) so a JPA slice does not
  start Kafka.

### 3.3 Kafka and asynchronous code

[OrderKafkaIntegrationIT](snippets/order-service/src/test/java/com/acme/invest/order/adapter/kafka/OrderKafkaIntegrationIT.java):

- **Producer side**: place an order through the real use case, consume `orders.v1` with a raw test
  consumer and assert key (= `orderId`, which keeps all events of one order on one partition and
  therefore ordered) and payload.
- **Consumer side**: publish a fill to `executions.v1` twice (at-least-once delivery means duplicates
  will happen) and assert the order is filled **once**.
- **Awaitility, never `sleep`**: `atMost` is a ceiling; the test continues as soon as the condition
  holds. To prove a **negative** ("the duplicate did not add another 3"), first wait for the positive
  effect, then use `during(3s)` to require the state to stay unchanged.
- **Test consumers**: a fresh `group.id` per test (never join the application's group and steal its
  partitions), `auto.offset.reset=earliest` (a record produced before partition assignment is not
  missed).
- Embedded Kafka (`spring-kafka-test`'s `@EmbeddedKafka`) is faster to start and fine for
  serialization tests; the container is closer to production (real broker version and config).
- Also worth testing in a real service: retry and dead-letter topic behaviour on a poison message
  (a payload that never deserializes must end in `executions.v1.DLT`, not block the partition),
  ordering under retries, and the transactional outbox (an event is published if and only if the DB
  transaction committed).

### 3.4 Transactions and concurrency

**`@Transactional` tests hide commit-time behaviour.** `@DataJpaTest` (and any test annotated
`@Transactional`) rolls back at the end. Fast and isolated, but:
- `INSERT`s may never be flushed, so constraint violations never fire: call `saveAndFlush`/`flush`.
- Lazy loading works inside the test transaction but fails in production outside it.
- `@TransactionalEventListener(AFTER_COMMIT)` and outbox relays never run.
- Two "concurrent" operations share one transaction and one connection: no race is possible.
For those cases, run without a test transaction (`@Transactional(propagation = NOT_SUPPORTED)` or a
plain `@SpringBootTest`) and clean up explicitly, as
[OrderJpaRepositoryTest](snippets/order-service/src/test/java/com/acme/invest/order/adapter/persistence/OrderJpaRepositoryTest.java)
does for optimistic locking.

**Concurrency test: no double spend.**
[CashReservationService](snippets/portfolio-service/src/main/java/com/acme/invest/portfolio/cash/CashReservationService.java)
reserves cash with one conditional `UPDATE ... WHERE balance - reserved >= :amount`. In PostgreSQL
under READ COMMITTED, a second `UPDATE` waiting on the same row lock re-checks its `WHERE` against the
newly committed row, so two reservations can never both pass the check. The naive version
(`SELECT available`, then `UPDATE`) is a check-then-act race.

[CashReservationConcurrencyIT](snippets/portfolio-service/src/test/java/com/acme/invest/portfolio/cash/CashReservationConcurrencyIT.java):
balance 1 000.00, 50 threads each try to reserve 100.00, all released at the same instant by a
latch. Assertions are **invariants**: exactly 10 winners, 40 rejected, reserved == balance, 10
reservation rows. Plus: 50 concurrent retries of the *same* order reserve once (idempotency). The test
is repeated, uses virtual threads but a connection pool large enough for real parallelism, and is not
`@Transactional`.

```mermaid
sequenceDiagram
    participant T1 as Thread 1 (order A, 600)
    participant T2 as Thread 2 (order B, 600)
    participant DB as PostgreSQL (balance 1000, reserved 0)
    Note over T1,DB: Naive: check-then-act
    T1->>DB: SELECT balance - reserved  -> 1000
    T2->>DB: SELECT balance - reserved  -> 1000
    T1->>DB: UPDATE reserved = reserved + 600
    T2->>DB: UPDATE reserved = reserved + 600  (reserved = 1200: double spend)
    Note over T1,DB: Atomic conditional update
    T1->>DB: UPDATE ... WHERE balance - reserved >= 600 (locks row, 1 row)
    T2->>DB: UPDATE ... WHERE balance - reserved >= 600 (waits for lock)
    T1->>DB: COMMIT
    DB-->>T2: re-evaluates WHERE on new row: 1000 - 600 < 600, 0 rows -> insufficient funds
```

Belt and braces: the `CHECK (reserved <= balance)` constraint means that even a buggy code path fails
loudly instead of silently overspending. Other valid designs: `SELECT ... FOR UPDATE` then update
(pessimistic), optimistic locking with `@Version` and retry, or a single-writer per account (partition
by account in Kafka). The test is the same for all of them; that is the point.

### 3.5 WireMock for outbound HTTP

[PricingClientWireMockTest](snippets/order-service/src/test/java/com/acme/invest/order/adapter/pricing/PricingClientWireMockTest.java)
runs the **real** `RestClient` against a WireMock server on a dynamic port:

- Successful mapping, and verification of the request (path, `Accept` header).
- 404 -> domain exception (`UnknownInstrumentException`), 503 -> `PricingUnavailableException`.
- A response delayed 2 s against a 500 ms read timeout fails **fast** (the test measures it): a slow
  dependency must not exhaust order-service's threads.
- Network faults (`CONNECTION_RESET_BY_PEER`).
- A price with more decimals than the currency allows fails loudly instead of being rounded.

Why not mock `RestClient`: its fluent API is not yours; a mock encodes your guess of how it behaves
(exceptions, status handling, timeouts) and the guess is never checked. WireMock checks your
assumptions about HTTP; it does not check that pricing-service really behaves that way. That is the
job of contract tests. For Spring integration there is also the official `wiremock-spring-boot`
integration, which registers WireMock servers and injects their URLs as properties.

### 3.6 Database migration tests

[FlywayMigrationIT](snippets/order-service/src/test/java/com/acme/invest/order/migration/FlywayMigrationIT.java):
- All migrations apply on an **empty** database and validate.
- A data migration is tested on data that existed **before** it: migrate to V1, insert a legacy
  row, migrate to latest, check the backfill (`time_in_force = 'DAY'`).
- Constraints we rely on exist (overfill impossible at the DB level).

Also:
- `spring.jpa.hibernate.ddl-auto=validate` in JPA tests fails the context if entities and the
  migrated schema disagree.
- **Expand/contract** for zero-downtime deploys: during a rolling deploy the old and new versions
  run against the same schema. Test that version N-1's integration tests still pass against schema
  N (run the previous release's test suite against the new migrations in CI) before you drop or
  rename anything.
- Test migrations against a production-sized copy (anonymised) in staging for duration and locking:
  `ALTER TABLE ... SET NOT NULL` on a large table can lock it for minutes.

### 3.7 LocalStack

[TradeConfirmationArchiveIT](snippets/order-service/src/test/java/com/acme/invest/order/adapter/archive/TradeConfirmationArchiveIT.java)
archives trade confirmations to S3 on LocalStack. What to be able to say:
- LocalStack emulates AWS APIs, not AWS behaviour exactly (IAM enforcement, limits, consistency
  details, Object Lock retention semantics). Keep a small suite against a real sandbox account.
- Since March 2026 LocalStack ships as a single image and recent releases require an account and an
  auth token (`LOCALSTACK_AUTH_TOKEN`), also in CI; pinning old tags means no fixes and growing drift.
  Check the current terms before building a pipeline on it.
- For DynamoDB specifically, DynamoDB Local (official AWS image) is another option.

---

## 4. Contract tests

### 4.1 Why

Each service deploys independently. The question before deploying order-service is: "will it still
work with the pricing-service and execution-service versions **currently in production**?" A shared
E2E environment answers it slowly and unreliably. Contracts answer it in seconds, per pair of
services.

### 4.2 Consumer-driven contracts with Pact

```mermaid
sequenceDiagram
    participant C as order-service CI (consumer)
    participant B as Pact Broker
    participant P as pricing-service CI (provider)
    C->>C: PricingClientPactTest: real client vs Pact mock server
    C->>B: publish pact (order-service vX, branch)
    B-->>P: webhook: contract changed
    P->>B: fetch pacts of all consumers (deployed + main)
    P->>P: replay interactions against real API (provider states set up)
    P->>B: publish verification result
    C->>B: can-i-deploy order-service vX to prod?
    B-->>C: yes, only if verified against the pricing-service version in prod
```

- The consumer declares **only what it uses**, with **matchers** for shapes (`"ask"` is a decimal
  string, `"currency"` is 3 uppercase letters). The provider can add fields freely and cannot remove
  or change used ones without a red build on its side.
- **Provider states** (`given("instrument US0378331005 is quoted in USD")`) tell the provider test
  how to set up data.
- **Events**: Pact message pacts work the same way for Kafka: the consumer states the message it can
  handle, the test feeds it to the real deserialization code
  ([ExecutionEventsPactTest](snippets/order-service/src/test/java/com/acme/invest/order/contract/ExecutionEventsPactTest.java)),
  and the provider verifies that the code producing `executions.v1` messages produces matching
  content.
- **can-i-deploy** turns contracts into a deploy gate.

### 4.3 Pact vs Spring Cloud Contract

| | Pact | Spring Cloud Contract |
|---|---|---|
| Who writes the contract | consumer (generated by consumer tests) | usually provider repo (Groovy/YAML DSL), consumers contribute via PR |
| Polyglot | yes (JVM, JS, Go, Python, ...) | JVM-centric (stub runner usable from others via Docker) |
| Provider side | verifies recorded pacts against the running API | generates provider tests from the DSL |
| Consumer side | Pact mock server | generated WireMock stubs via Stub Runner |
| Messaging | message pacts (V3/V4) | supported (Spring Cloud Stream, Kafka) |
| Infrastructure | Pact Broker / PactFlow, can-i-deploy | stubs published as Maven artifacts |
| Fits best | many consumers, mixed languages, consumer-driven culture | all-Spring shop, provider-owned APIs |

### 4.4 Schema compatibility in CI

For Kafka with a schema registry, compatibility is checked per subject:
- **BACKWARD** (Confluent's default): the new schema can read data written with the previous one.
  Upgrade **consumers first**. Allowed: delete fields, add optional fields (with defaults).
- **FORWARD**: data written with the new schema can be read with the previous one. Upgrade
  **producers first**. Allowed: add fields, delete optional fields.
- **FULL**: both. `_TRANSITIVE` variants check against all previous versions, not only the last.

For long-retention topics that get replayed (positions rebuilt from `executions.v1`), use the
transitive mode: a new consumer must read events written years ago.

In CI: the Confluent Maven plugin's `test-compatibility` goal checks local schemas against the
registry; `test-local-compatibility` compares against previous schema files without a registry (see
the [build fragment](snippets/build/quality-plugins-fragment.xml)). Breaking changes go into a new
topic version (`orders.v2`) with a migration period, which is why topics carry a version suffix.

Schema checks and contracts are complementary: the registry guarantees the schema evolves
compatibly; a contract guarantees that the fields consumers actually rely on are produced with the
semantics they expect (e.g. `price` is a decimal string in the trade currency, not in EUR).

---

## 5. End-to-end and non-functional testing

### 5.1 Thin E2E

A handful of business journeys through the deployed system, at API level, in staging:
1. Place a LIMIT buy -> fill arrives -> position and cash updated -> notification sent.
2. Place and cancel before fill -> reservation released.
3. Insufficient funds -> rejected, nothing reserved.

Why so few: each one is slow, depends on shared data and environment health, and when red it rarely
tells you where. Everything they could catch more cheaply must be caught lower. Write them
asynchronous-aware (poll with ceilings), with their own synthetic accounts, idempotent setup, and
make their failure output point to traces (propagate a correlation id and print the trace link).

### 5.2 Performance and load testing

Types: **load** (expected peak), **stress** (find the breaking point and how it breaks), **spike**
(market open, a news event), **soak** (hours: memory leaks, connection leaks, growing lag).

[place-order-load.js](snippets/performance/place-order-load.js) (k6):
- **Open model** (`ramping-arrival-rate`): requests arrive at a rate regardless of response time.
  A closed model (fixed VUs waiting for responses) slows itself down when the system slows down and
  under-reports latency (coordinated omission).
- **Thresholds** on p95/p99 per endpoint, server-error rate separated from business rejections (422
  is a valid answer), and **asynchronous completion time** (order visible as VALIDATED), because a fast
  201 in front of a growing Kafka backlog is still a slow system. Thresholds make k6 exit non-zero,
  so the run is a CI gate.
- Warm-up stage before measuring (JIT, pools, caches).

What to watch besides the client-side numbers: CPU and GC pauses, Hikari pool wait time and active
connections, DB locks and slow queries, Kafka consumer lag per partition, thread pool / virtual thread
pinning, downstream latency, error logs. Find the **first saturated resource**.

Environment: production-like sizing and data volumes, realistic key distribution (many accounts,
hot instruments at market open), isolated from other tests. k6 (JavaScript scripts, Go engine) and
Gatling (Scala/Java/Kotlin DSL on the JVM) are both fine; pick what the team will maintain.

### 5.3 Resilience and chaos testing

Start from hypotheses: "if pricing-service answers in 3 s, order placement for LIMIT orders is
unaffected and MARKET orders fail fast with a clear error within 600 ms".
- In CI: WireMock delays and faults (section 3.5), Toxiproxy (Testcontainers module) between the
  service and PostgreSQL/Kafka to inject latency, bandwidth limits, and connection cuts.
- In staging/production: AWS Fault Injection Service (stop instances, throttle APIs, inject latency),
  game days with a defined blast radius, stop conditions tied to alarms, and a rollback plan.
- Verify: timeouts everywhere, retries with backoff and jitter only for idempotent operations,
  circuit breakers open and close, idempotency under retries, DLQ handling, alarms fire, runbooks work.

### 5.4 Security testing in the pipeline

| Check | What it finds | When |
|---|---|---|
| SAST (CodeQL, Semgrep, SonarQube) | injection, unsafe deserialization, weak crypto in our code | every PR |
| SCA / dependency scanning (Dependabot, OWASP Dependency-Check, Snyk, Trivy) | known CVEs in libraries | every PR + daily on main (new CVEs appear on old code) |
| Secret scanning (gitleaks, platform push protection) | committed credentials | pre-commit + PR |
| Container and IaC scanning (Trivy/Grype, Checkov/tfsec) | vulnerable base images, open security groups | image build, IaC PRs |
| DAST (OWASP ZAP baseline) | missing headers, misconfigurations, some injection | against staging after deploy |
| Security unit/integration tests | broken authorization | every PR |

The last row matters most in a broker and no scanner does it for you: tests that user A cannot read,
cancel or place orders on account B (IDOR), that a token for one account cannot be replayed on
another, that amounts and quantities are validated server-side. Write them as `@WebMvcTest` /
`@SpringBootTest` tests with `spring-security-test` (`@WithMockUser`, JWT post-processors).

---

## 6. TDD, BDD, test data, naming, legacy code

### 6.1 TDD, honestly

Red-green-refactor: write a failing test, make it pass simply, refactor with the test as a net.

Where it pays off clearly: domain logic with clear rules (fees, allocation, state machine),
bug fixes (write the failing test that reproduces the bug first, so it can never come back),
and APIs you design from the caller's side.

Where it is awkward: exploratory spikes (throw-away code; write tests when you keep it), heavy
framework glue (better covered by slice/integration tests afterwards), UI layout.

Honest assessment: the evidence that TDD by itself yields fewer defects is mixed; the dependable
benefits are design pressure (code that is hard to test is usually badly coupled), a fast feedback
loop, and a regression suite as a by-product. What matters to me is that tests exist, are written
close in time to the code, and were seen to fail at least once (a test that never failed may test
nothing).

### 6.2 BDD, honestly

Given/When/Then scenarios as a shared language with product and compliance. Useful when business
people actually read and co-write the scenarios (fee rules, eligibility rules per country). Costly
when only developers read them: Gherkin plus step-definition glue is another layer to maintain. A
middle ground: given/when/then structure and business-readable test names in plain JUnit, and
parameterized tables (CSV files finance can review) for rule-heavy logic.

### 6.3 Test data builders and object mothers

- [OrderBuilder](snippets/order-domain/src/test/java/com/acme/invest/order/testdata/OrderBuilder.java):
  every field has a valid, boring default; a test sets only what it is about
  (`anOrder().selling().withQuantity("0.5").inStatus(ROUTED).build()`). When `Order` gains a field,
  one class changes, not 200 tests.
- [Orders](snippets/order-domain/src/test/java/com/acme/invest/order/testdata/Orders.java) (object
  mother): named scenarios (`routedLimitBuy()`, `partiallyFilled("7")`). Keep it small; when it grows
  40 near-identical methods, go back to the builder.
- Trade-off: a builder that sets the status directly can create states the domain would never produce;
  keep the record's invariants in its constructor so even builders cannot create nonsense, and rely on
  state-machine tests for the transitions themselves.
- Share builders across modules with a `test-jar` or `java-test-fixtures` (Gradle) so integration tests
  reuse them.

### 6.4 Naming and structure

- Name tests as behaviour: `a_quote_older_than_five_seconds_is_never_used_to_reserve_cash`, not
  `testPlace2`. The name is the documentation when it fails.
- Structure every test as given / when / then (blank lines or comments), one "when" per test.
- Keep setup visible: hidden magic in a 200-line base class makes failures hard to understand.
- Assert on outcomes the business cares about, with specific assertions and helpful messages.

### 6.5 Testing legacy code

Legacy code is code without tests (Michael Feathers' definition). To change it safely:
1. **Characterisation tests**: record what the code currently does (even if it looks wrong), e.g. run
   the old fee calculation for a few thousand real-looking inputs and snapshot the outputs (approval /
   golden-master testing). Now any change in behaviour shows up.
2. Find or create **seams**: extract an interface around the static `PricingUtil.getPrice()`, inject a
   `Clock` instead of `new Date()`, so the code can run in a test.
3. Refactor in small steps under the tests, then write proper behaviour tests and delete the snapshots
   that no longer earn their keep.
4. If the snapshot reveals a bug, decide explicitly (with the business) whether to fix it; clients
   may have been billed by the buggy rule.

---

## 7. Testing AI-generated code

Brief, because [../12-ai-assisted-engineering/](../12-ai-assisted-engineering/) covers the workflow.
What changes for testing:

- **Tests become the specification.** When an agent writes the implementation, the human-owned
  artefacts are the requirements, the tests and the review. Write or at least carefully review the
  tests (especially properties and contracts) **before** letting the agent implement, and run them to
  see them fail first.
- **Review generated tests for vacuous assertions**: tests with no assertion; `assertThat(x)` with
  nothing after it; `assertNotNull` on something that cannot be null; asserting on the mock's own
  stubbed value (`when(repo.find()).thenReturn(o); assertThat(service.get()).isEqualTo(o)` with no
  logic in between); asserting that an immutable object "did not change"; catching exceptions and
  passing; tests that mirror the implementation line by line; expected values computed with the same
  code under test.
- **Do not let the agent "fix" a red test by changing the assertion** unless you agree the spec was
  wrong. Treat edits to existing tests in an AI-generated diff as the first thing to review.
- **Mechanical judges**: mutation testing (PIT) measures whether generated tests would catch bugs;
  ArchUnit rules catch pattern drift (doubles for money, `Instant.now()`, field injection); coverage
  shows untested branches. These scale better than reading every line.
- Generated code tends to over-mock and to miss concurrency and idempotency cases; those are exactly
  the integration tests in section 3 that should exist anyway.

---

## 8. CI pipeline and quality gates

```mermaid
flowchart LR
    A[PR opened] --> B["Stage 1 (1-3 min)<br/>compile, unit, property,<br/>ArchUnit, JaCoCo floor, SAST"]
    A --> C["Stage 2 (parallel)<br/>dependency + secret scan"]
    B --> D["Stage 3 (5-10 min, sharded)<br/>Testcontainers ITs:<br/>persistence | messaging | http"]
    B --> E["Stage 4<br/>Pact consumer tests, publish,<br/>schema compatibility, can-i-deploy"]
    D --> F{merge to main}
    E --> F
    C --> F
    F --> G["main only: PIT mutation (domain)"]
    F --> H["build image once, scan, sign"]
    H --> I["staging: deploy, smoke,<br/>thin E2E, DAST, short k6"]
    I --> J["production: canary +<br/>automated analysis, synthetic checks"]
```

See [order-service-ci.yaml](snippets/ci/.github/workflows/order-service-ci.yaml).

**Parallelisation**
- Run independent jobs in parallel (scans do not wait for tests).
- Shard integration tests by JUnit tag across runners (`-Dgroups=messaging`).
- Within a JVM: JUnit parallel execution for classes that share no state; Failsafe `forkCount` for
  container-heavy suites. Tests must be isolated (unique ids) before any of this is safe.
- Cache dependencies; reuse Spring contexts (few variations); share containers per context.
- Test impact analysis / running only affected modules helps in a monorepo; run the full suite on
  main anyway.

**Quality gates** (all blocking):

| Gate | Threshold (example) | Why this one |
|---|---|---|
| All tests green | 100% | obviously |
| Branch coverage floor on domain modules | e.g. 80%, never decreasing | stops erosion; not a target |
| Mutation score on domain (main/nightly) | e.g. 75% | tests that actually catch bugs |
| ArchUnit rules | 0 violations | architecture and money rules |
| SAST / SCA | no new high/critical without an approved exception | supply chain and code vulnerabilities |
| Contract verification + can-i-deploy | pass | independent deploys without breaking others |
| Schema compatibility | pass for the subject's mode | consumers keep working |
| Performance smoke | p95 / error-rate thresholds | catch big regressions before production |
| Flaky-test budget | quarantined tests have an owner and a date | keeps red meaningful |

Principles: fail fast (cheap first), same commands locally and in CI, build the artifact once and
promote the same image digest, keep the main pipeline under ~10-15 minutes or people stop waiting
for it and start merging around it.

---

## 9. Version notes

The snippets follow the brief (Spring Boot 3.x, Java 21). As of December 2026 the Spring team has
published Spring Boot 3.5.16 as the **last OSS release of 3.5.x** and recommends 4.0/4.1. What changes
for tests when you move to Boot 4 (check the migration guide for your exact version):

| Topic | Boot 3.5 (snippets) | Boot 4 |
|---|---|---|
| Mock beans | `@MockitoBean` / `@MockitoSpyBean` (Boot's `@MockBean` deprecated since 3.4) | `@MockBean`/`@SpyBean` removed |
| Test dependencies | `spring-boot-starter-test` | per-technology test starters, e.g. `spring-boot-starter-webmvc-test`, `spring-boot-starter-data-jpa-test` |
| Slice packages | `org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest`, `...orm.jpa.DataJpaTest` | `org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest`, `org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest` |
| MockMvc / TestRestTemplate in `@SpringBootTest` | `@AutoConfigureMockMvc`; `TestRestTemplate` available with a real web environment | the migration guide says `@SpringBootTest` no longer provides them on its own: add `@AutoConfigureMockMvc`, and `@AutoConfigureTestRestTemplate` (or use `RestTestClient`) |
| Testcontainers | 1.21: `org.testcontainers.containers.PostgreSQLContainer`, artifact `postgresql` | 2.x: `org.testcontainers.postgresql.PostgreSQLContainer`, artifact `testcontainers-postgresql` |
| JUnit | 5.12 | 6 (Java 17 baseline) |
| Jackson | 2 (`com.fasterxml.jackson`) | 3 (`tools.jackson`, annotations unchanged) |

---

## 10. Common mistakes / red flags

- Testing with H2 "in PostgreSQL mode" and discovering locking, `ON CONFLICT`, numeric or JSONB
  differences in production.
- Mocking everything, including `Money`, the repository in a repository test, or `RestClient`.
- `Thread.sleep` in tests; fixed ports; tests that pass only in a certain order.
- `@Transactional` on concurrency or outbox tests (the race and the commit never happen).
- `assertEquals(new BigDecimal("10.0"), amount)` failing (or passing) for scale reasons; money as
  `double` in test data or JSON.
- `Instant.now()` in business code; tests asserting "within a second of now".
- 100% coverage target, assertion-free tests, and generated tests that restate the implementation.
- A shared E2E environment as the main safety net; hundreds of slow, flaky UI/E2E tests.
- Ignoring or endlessly rerunning flaky tests; "advisory" gates nobody looks at.
- No idempotency test for Kafka consumers, even though at-least-once delivery guarantees duplicates.
- No test that the system fails fast when a dependency is slow (missing timeouts).
- Migrations only ever tested against an empty database; destructive migrations in the same release
  that stops using a column.
- Contracts that pin every field and exact value (brittle), or no contracts at all and "we'll see in
  staging".
- Synthetic production tests on accounts that are not flagged and end up in client or regulatory
  reports.
- Many Spring context variations (different `@MockitoBean` sets per class) making the suite slow.

---

## 11. Interview questions

**1. Test pyramid or honeycomb for microservices?**
Depends on where the logic is. For a service that is mostly integration glue (consume event, persist,
publish), most value comes from integration tests through its real edges with Testcontainers; for the
domain core, many fast unit and property tests. Between services I use contracts rather than a large
E2E suite, and keep E2E to a few journeys. The shape is the result of choosing the cheapest test that
catches each risk.

**2. What do you mock and what not?**
I mock ports to other processes that I own (pricing client interface, event publisher, cash
reservation port) and verify commands sent to them. I don't mock values, pure logic, time (I use
`Clock.fixed`), the database in persistence tests, or third-party APIs like `RestClient` (WireMock or a
wrapper port instead). Over-mocking gives tests that pass while the seams are broken.

**3. Stub vs mock vs fake?**
A stub returns canned data to drive the code (indirect input); a mock is verified for the calls it
received (indirect output); a fake is a working simplified implementation (in-memory repository, fixed
clock). Stub queries, verify commands, and never verify a call you only stubbed.

**4. How do you test that a Kafka consumer is idempotent?**
Real broker and DB via Testcontainers; publish the same execution event twice; wait with Awaitility
until the first effect is visible; then assert with `during(...)` that the state stays at "applied once".
Production code inserts the execution id into a processed-messages table in the same transaction as
the update, so the duplicate hits the primary key.

**5. How do you test async code without flakiness?**
No sleeps. Awaitility polling an observable condition with a generous ceiling; unique ids and
consumer groups per test; `auto.offset.reset=earliest`; to prove something did not happen, first wait
for a positive signal, then check it stays unchanged for a window.

**6. How would you prove two concurrent orders cannot spend the same cash?**
A test without a test transaction, against real PostgreSQL: fund an account with 1 000, release 50
threads at once through a latch, each reserving 100. Assert exactly 10 successes and reserved == balance;
repeat it. The implementation uses a single conditional UPDATE (or row lock / optimistic version), with
a CHECK constraint as last defence. The naive read-then-update fails this test.

**7. Why not H2 for repository tests?**
It is a different database: locking, isolation behaviour, SQL dialect (`ON CONFLICT`, JSONB, window
functions), numeric types and constraint timing differ. Testcontainers gives the production engine in
seconds, and `@ServiceConnection` removes the configuration boilerplate.

**8. What is the problem with `@Transactional` tests?**
They roll back, so nothing is committed: constraint violations may not be flushed, commit listeners and
outbox relays never run, lazy loading works when it would fail in production, and concurrent operations
share one transaction. Flush explicitly, or run those tests without a test transaction and clean up.

**9. Is 90% coverage good?**
It says 90% of lines ran, not that they were checked. I use coverage to find untested risky code and as
a floor against erosion, and mutation testing to judge whether the tests would catch bugs. A target
invites assertion-free tests.

**10. What is mutation testing and when do you run it?**
PIT introduces small bugs (flip a comparison, remove a call) and reruns the tests; surviving mutants show
behaviour no test checks. It is slow, so I run it on domain modules, on main or nightly or incrementally,
with a threshold as a floor, and I read survivors because some are equivalent mutants.

**11. What is property-based testing and where would you use it in a broker?**
State an invariant for all inputs and let the engine generate and shrink cases. Money allocation must
conserve the total and keep each share within one minor unit of its fair value; an order never leaves a
terminal state and never overfills; serialization round-trips. It finds cases nobody writes by hand; here
it caught a round-robin allocation bug that example tests missed.

**12. Consumer-driven contracts: how do they work and why?**
The consumer's tests record the interactions it relies on (with matchers) into a pact; the provider's CI
replays all consumers' pacts against its real API; a broker answers can-i-deploy for a given version and
environment. It replaces slow shared E2E environments for compatibility questions and lets teams deploy
independently. For events, message pacts plus schema-registry compatibility checks.

**13. BACKWARD vs FORWARD compatibility?**
BACKWARD: the new schema reads old data, so consumers upgrade first (default in Confluent Schema
Registry). FORWARD: old schema reads new data, so producers upgrade first. FULL is both; transitive
variants check all versions, which matters when topics are replayed from the beginning.

**14. How do you test time-dependent logic?**
Inject `Clock`; use `Clock.fixed` for exact assertions and an offset or mutable test clock to move time;
test boundaries (exactly the TTL, DST, market close in the exchange's zone, month end). Enforce with an
ArchUnit rule against `now()`.

**15. How do you handle flaky tests?**
Treat them as bugs. Detect (rerun reports), quarantine with owner and deadline outside the blocking gate,
fix the root cause (usually waits, shared state, time, ordering, ports), or delete. Never normalise
"rerun until green".

**16. What does a load test need to be meaningful?**
Production-like environment and data, an open workload model at realistic rates (including a market-open
spike), warm-up, percentiles not averages, error rate split from business rejections, asynchronous
completion time, and server-side saturation metrics (pool waits, GC, consumer lag) to find the first
bottleneck. Thresholds so it can gate a release.

**17. What do you test in production and how do you keep it safe?**
Canaries with automated metric analysis and rollback, synthetic transactions on flagged synthetic
accounts excluded from client and regulatory reporting, feature flags with kill switches, and
reconciliation jobs. Shadow traffic must never cause side effects such as routing to the market.

**18. How do you test code an AI assistant wrote?**
The tests are the spec, so I write or review them first and see them fail; I review generated tests for
vacuous assertions and for tests that restate the implementation; I don't accept changed assertions
without a spec decision; PIT, ArchUnit and coverage give me mechanical checks that scale.

**19. TDD: do you do it?**
For domain rules and bug fixes, yes: a failing test first is the fastest feedback loop and guarantees the
test can fail. For framework glue I prefer slice and integration tests right after the code, and for
spikes no tests until the code survives. What I insist on is that every test has been seen to fail once.

**20. How do you test a database migration safely?**
Apply all migrations to an empty real database in CI; test data migrations by migrating to the previous
version, inserting old-shape data and migrating forward; validate entities against the schema; use
expand/contract and run the previous release's tests against the new schema; time heavy migrations on
a production-sized copy.

---

## 12. Explain it in 60 seconds

"Testing strategy for me is risk management. In a broker the expensive failures are wrong money, illegal
order states, duplicated processing, races on balances and broken integrations between services, so I
point the tests at those. The domain core, the money type, fees and the order state machine, gets fast
unit tests and property tests that prove invariants like 'allocation never loses a cent' and 'a filled
order never changes'. The services themselves are mostly glue, so most of their tests run through real
edges: Spring slices and Testcontainers with real PostgreSQL and Kafka, Awaitility for async, a real
multi-threaded test that proves no double spend, WireMock for slow or failing dependencies. Between
services I use consumer-driven contracts and schema-registry compatibility checks instead of a big
shared end-to-end environment, and I keep end-to-end tests to a few journeys. I mock only ports I own,
inject the clock, treat coverage as a floor and use mutation testing to see whether tests bite. The
pipeline runs cheap checks first, blocks on every gate, builds once and promotes, and production is
verified with canaries, synthetic checks and reconciliation."
