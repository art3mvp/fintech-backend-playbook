# Design patterns that actually appear in Spring codebases

This document covers only the patterns you will meet, or be asked about, in a real Spring Boot service. For each pattern it gives the intent in one line, the Acme Invest example, how Spring itself uses the pattern, and the trap to avoid. Code lives in [`snippets/patterns`](snippets/patterns/src/main/java/com/acme/invest/order/patterns). The examples reuse the hexagonal domain types (`Money`, `Isin`, `Order`).

---

## Strategy

**Intent:** a family of interchangeable algorithms behind one interface, selected at runtime.

**Example 1: validation per order type.** [`OrderTypeValidator`](snippets/patterns/src/main/java/com/acme/invest/order/patterns/strategy/OrderTypeValidator.java) has one implementation per `OrderType` (`MarketOrderValidator`, `LimitOrderValidator` with a fat-finger check). [`OrderValidators`](snippets/patterns/src/main/java/com/acme/invest/order/patterns/strategy/OrderValidators.java) receives `List<OrderTypeValidator>` from Spring and indexes it in an `EnumMap`. It **fails at startup** if a type has zero or two validators:

```java
public OrderValidators(List<OrderTypeValidator> validators) {
    this.byType = validators.stream().collect(Collectors.toMap(
            OrderTypeValidator::supports, Function.identity(),
            (a, b) -> { throw new IllegalStateException("Two validators for " + a.supports()); },
            () -> new EnumMap<>(OrderType.class)));
    for (var type : OrderType.values()) {
        if (!byType.containsKey(type)) throw new IllegalStateException("No validator registered for " + type);
    }
}
```

**Example 2: fee calculation per pricing plan.** [`FeePolicy`](snippets/patterns/src/main/java/com/acme/invest/order/patterns/strategy/FeePolicy.java) is a functional interface, so simple plans are lambdas (`FeePolicy.flat(...)`). [`PercentageWithMinimumFeePolicy`](snippets/patterns/src/main/java/com/acme/invest/order/patterns/strategy/PercentageWithMinimumFeePolicy.java) implements `max(notional × rate, minimum)`.

**Spring's use:** injecting `List<T>` or `Map<String, T>` (keyed by bean name) is Spring's built-in strategy registry. `PlatformTransactionManager`, `HttpMessageConverter` and `PasswordEncoder` are all strategies.

**Trap:** a strategy chosen by `if/else` on a string from the database recreates the switch you wanted to avoid. Key strategies by an enum, and validate completeness at startup. With a `sealed` hierarchy and pattern-matching `switch`, a plain switch can be as good: the compiler checks exhaustiveness. Prefer Strategy when implementations need **injection** (beans, config) or are added by other teams.

---

## Factory

**Intent:** encapsulate *how* an object is created and which concrete type you get.

- **Static factories on the domain:** `Order.newOrder(...)` enforces creation invariants and starts in `NEW`. `Order.rehydrate(...)` reloads from storage with no rules and no events. `Money.of("10.00", "EUR")` and `OrderId.newId()` are value-object factories. These are the most common and most useful factories.
- **Assembling strategies:** [`FeePolicyFactory`](snippets/patterns/src/main/java/com/acme/invest/order/patterns/factory/FeePolicyFactory.java) chooses the base plan and wraps it with country decorators, so callers never `new` a concrete policy:

```java
public static FeePolicy create(PricingPlan plan, CountryFeeConfig country, String currency) {
    FeePolicy base = switch (plan) {
        case FREE_TIER -> FeePolicy.flat(Money.of("0", currency));
        case STANDARD -> new PercentageWithMinimumFeePolicy(new BigDecimal("0.0025"), Money.of("1.00", currency));
        case ACTIVE_TRADER -> FeePolicy.flat(Money.of("0.99", currency));
    };
    if (country.transactionTaxRate().signum() == 0) return base;
    return new TransactionTaxFeePolicy(base, country.transactionTaxRate(),
            draft -> country.taxableIsinPrefixes().stream().anyMatch(p -> draft.isin().value().startsWith(p)));
}
```

**Spring's use:** the container itself is a factory. `@Bean` methods are factory methods, and `FactoryBean<T>` is the old-style extension point.

**Trap:** an "AbstractFactoryFactory" for objects with one implementation. Use a constructor until creation becomes non-trivial or must enforce rules.

---

## Template Method

**Intent:** a base class fixes the steps of an algorithm in a `final` method; subclasses fill in specific steps.

[`AbstractIdempotentEventHandler`](snippets/patterns/src/main/java/com/acme/invest/order/patterns/template/AbstractIdempotentEventHandler.java) implements *dedupe → handle → mark processed* for every Kafka consumer. [`ExecutionReportHandler`](snippets/patterns/src/main/java/com/acme/invest/order/patterns/template/ExecutionReportHandler.java) only implements `doHandle`:

```java
public final void handle(String eventId, E event) {
    if (processedEvents.alreadyProcessed(eventId)) return;   // at-least-once => duplicates
    doHandle(event);                                          // the hook
    processedEvents.markProcessed(eventId);                   // same DB tx as doHandle in a real impl
}
protected abstract void doHandle(E event);
```

**Spring's use:** `AbstractRoutingDataSource` and `OncePerRequestFilter` (`doFilterInternal`) are true template methods. `JdbcTemplate`, `KafkaTemplate`, `TransactionTemplate` and `RestTemplate` are named "templates" but use **callbacks** (you pass a lambda): the same idea, done through composition. That distinction is a good interview detail.

**Trap:** deep inheritance chains. Today, prefer composition (pass a function, or wrap with a decorator) unless the skeleton is small, stable and must not be bypassed.

---

## Decorator

**Intent:** add behaviour by wrapping an object that has the same interface, without modifying it.

- [`TransactionTaxFeePolicy`](snippets/patterns/src/main/java/com/acme/invest/order/patterns/decorator/TransactionTaxFeePolicy.java) adds a financial-transaction tax on top of any fee plan, for buys of in-scope instruments. Rates and scope come from configuration because they vary by country and change over time.
- [`CachingReferencePriceAdapter`](snippets/patterns/src/main/java/com/acme/invest/order/patterns/decorator/CachingReferencePriceAdapter.java) wraps the `ReferencePricePort` adapter with a sub-second TTL cache. The use case does not change; the composition root decides to wrap it:

```java
@Bean
ReferencePricePort referencePricePort(RestClient pricingClient, Clock clock) {
    return new CachingReferencePriceAdapter(new PricingReferencePriceAdapter(pricingClient),
                                            Duration.ofMillis(500), clock);
}
```

**Spring's use:** **all of Spring AOP.** `@Transactional`, `@Cacheable`, `@Async`, `@Retryable` and `@PreAuthorize` work by wrapping your bean in a proxy that implements the same interface (JDK proxy) or subclasses it (CGLIB).

**Traps, specific to Spring:**
- **Self-invocation:** `this.placeOrder()` inside the same bean bypasses the proxy, so there is no transaction and no cache. Move the method to another bean, or use `TransactionTemplate`.
- `@Transactional` on `private` methods, or on `final` methods/classes with CGLIB, is silently ignored.
- Decorator order matters: is a retry *inside* or *outside* the transaction? With annotations, the order is controlled by advisor `@Order`; with explicit decorators, it is visible in code.

---

## Adapter

**Intent:** convert one interface into another that the client expects.

In hexagonal architecture, **every class in `adapter.*` is a GoF adapter**:
- [`PortfolioBuyingPowerAdapter`](snippets/hexagonal/src/main/java/com/acme/invest/order/adapter/out/portfolio/PortfolioBuyingPowerAdapter.java) adapts portfolio-service's REST/JSON contract to the `BuyingPowerPort` interface. It is also an **anti-corruption layer**, because their model (`availableCash` as a string, their field names) stops at this class.
- [`OrderPersistenceAdapter`](snippets/hexagonal/src/main/java/com/acme/invest/order/adapter/out/persistence/OrderPersistenceAdapter.java) adapts Spring Data JPA to `OrderRepository`.
- [`KafkaOrderEventPublisher`](snippets/hexagonal/src/main/java/com/acme/invest/order/adapter/out/messaging/KafkaOrderEventPublisher.java) adapts `KafkaTemplate` to `OrderEventPublisher`.

**Spring's use:** `HandlerAdapter` (lets `DispatcherServlet` call any handler type), `HttpMessageConverter`, and `MessageListenerAdapter`.

**Trap:** "adapters" that only rename methods and still expose the technology's types (`ProducerRecord`, `Pageable`). An adapter must translate types too.

---

## Observer

**Intent:** a subject notifies registered observers without knowing them.

Spring's `ApplicationEventPublisher` plus listeners is Observer, with **transaction-phase awareness** added. See [`OrderPlacedListeners`](snippets/patterns/src/main/java/com/acme/invest/order/patterns/observer/OrderPlacedListeners.java) and the layered [`OrderEventKafkaPublisher`](snippets/layered/src/main/java/com/acme/invest/order/messaging/OrderEventKafkaPublisher.java).

| Listener | Runs | If it throws | Use for |
|---|---|---|---|
| `@EventListener` | Synchronously, inside the publisher's transaction | The order rolls back | Work that must be atomic with the order (audit row) |
| `@TransactionalEventListener(phase = AFTER_COMMIT)` | After a successful commit, same thread | Order already committed; exception is logged, not propagated to roll back | Side effects that must happen only for committed data (Kafka send, notifications) |
| `@TransactionalEventListener(phase = BEFORE_COMMIT)` | Just before commit, inside the transaction | Rolls back | Last-moment validation, flushing related writes |
| `@Async` + `AFTER_COMMIT` | After commit, another thread | Isolated | Slow side effects. Needs `@EnableAsync` and a bounded executor |
| Spring Modulith `@ApplicationModuleListener` | `@Async` + `@Transactional(REQUIRES_NEW)` + `@TransactionalEventListener` | Publication stays incomplete in the registry and can be resubmitted | Cross-module integration in a modular monolith |

```java
@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
public void on(OrderPlacedEvent event) {
    kafkaTemplate.send("orders.v1", event.accountId(), event);
}
```

**Traps:**
- `@TransactionalEventListener` with **no active transaction** silently drops the event unless `fallbackExecution = true`.
- In `AFTER_COMMIT`, the original transaction is finished. Writes there need `@Transactional(propagation = REQUIRES_NEW)`.
- In-memory events are lost if the JVM dies. For anything that must reach another service, use an outbox or the Modulith publication registry.
- Observers hide control flow. Twenty listeners on one event make the system hard to reason about, so keep them few and named after the reaction they perform.

---

## Builder

**Intent:** construct complex objects step by step, with readable optional parameters.

The most valuable form in a Spring codebase is the **test data builder**. See [`OrderTestDataBuilder`](snippets/patterns/src/main/java/com/acme/invest/order/patterns/builder/OrderTestDataBuilder.java):

```java
var order = anOrder().sell().limit("152.10", "USD").quantity("3").build();  // defaults for everything else
```

Its `build()` goes through `Order.newOrder(...)`, so a test **cannot** construct an invalid order by accident.

**Spring's use:** `RestClient.builder()`, `WebClient.builder()`, `UriComponentsBuilder`, `MockMvcRequestBuilders` and `ResponseEntity.created(...).body(...)`.

**Trap:** Lombok `@Builder` on domain objects or JPA entities. It generates a path that **bypasses invariants** (a LIMIT order with no price). With Java records, a builder is rarely needed in production code. Use a factory with named parameters, or a small dedicated builder that validates in `build()`.

---

## Specification

**Intent:** encapsulate a business rule as a named, composable predicate.

- **Domain specification:** [`Specification<T>`](snippets/patterns/src/main/java/com/acme/invest/order/patterns/specification/Specification.java) with `and/or/not`, and [`TradingEligibility`](snippets/patterns/src/main/java/com/acme/invest/order/patterns/specification/TradingEligibility.java). The rule reads like the rulebook, and each part is testable on its own:

```java
public static Specification<TradeContext> canTrade() {
    return accountActive()
            .and(instrumentTradable())
            .and(restrictedForAccount().not())
            .and(appropriatenessSatisfied());
}
```

- **Query specification:** Spring Data JPA's `Specification<T>` composes WHERE fragments for dynamic search screens. See [`OrderSearchSpecifications`](snippets/patterns/src/main/java/com/acme/invest/order/patterns/specification/OrderSearchSpecifications.java). The repository must extend `JpaSpecificationExecutor<T>`.

**Trap:** using JPA `Specification` (built from string attribute names) inside the domain ties it to JPA. Keep query specifications in the persistence adapter or on the query side (CQRS), and domain specifications in the domain.

---

## Anti-patterns

### God service

```java
@Service
public class OrderService {             // 2,500 lines, 19 dependencies
    public OrderResponse placeOrder(...)       { /* 150 lines */ }
    public void cancelOrder(...)               { /* copies half of placeOrder's checks */ }
    public void amendOrder(...)                { /* copies the other half */ }
    public void onFill(...)                    { /* Kafka listener method in the same class */ }
    public Page<OrderDto> search(...)          { /* read logic mixed with write logic */ }
    public byte[] exportCsv(...)               { /* reporting */ }
    public void recalculateFeesNightly()       { /* @Scheduled */ }
}
```

**Symptoms:** a dozen or more constructor parameters, test classes with 10+ mocks, merge conflicts on every PR, and "helper" services created to share private methods.
**Fix:** split by **use case** (one class per command: `PlaceOrderService`, `CancelOrderService`), move rules into the aggregate, separate queries (CQRS-lite), and put listeners and schedulers in their own adapters. A rule of thumb: if you cannot name a class without "and" or "Manager", split it.

### Leaking JPA entities through the API

```java
@GetMapping("/{id}")
public OrderEntity get(@PathVariable UUID id) {      // entity as the API response
    return repository.findById(id).orElseThrow();
}
```

**Why it hurts:**
1. **Coupling:** renaming a column or a field breaks clients, so the schema becomes a public contract.
2. **Lazy loading:** serialising a lazy association triggers queries during JSON rendering (with `open-in-view=true`), or a `LazyInitializationException` (with it off). It can also cause N+1 queries or infinite recursion on bidirectional relations.
3. **Security:** internal fields (`version`, internal flags, other customers' data via associations) leak. With `@RequestBody OrderEntity`, it is **mass assignment**: a client can set `status=FILLED`.
4. **Validation and invariants are bypassed**: Jackson calls setters directly.

**Fix:** dedicated request/response DTOs (records), explicit mapping, `spring.jpa.open-in-view=false`, and an ArchUnit rule: "classes in `..controller..` must not depend on `@Entity` classes".

### Transaction script everywhere

A transaction script (one procedure per request, operating on data) is **fine** for simple flows. It becomes an anti-pattern when:
- the same rule is re-implemented in several scripts (validation in `place` and `amend`),
- state transitions are enforced by convention ("everyone remembers to check status first"),
- or the script mixes I/O and decisions so thoroughly that the decision can only be tested with a full mock setup.

**Fix:** extract decisions into the domain (rich aggregate, value objects, specifications) and leave the script as thin orchestration. This is exactly the difference between `OrderService.placeOrder` (layered) and `PlaceOrderService` + `Order.validate` (hexagonal).

### Spring-specific red flags (quick list)

| Red flag | Why |
|---|---|
| Field injection (`@Autowired` on fields) | Hides dependencies, prevents immutability, and forces a Spring context or reflection in tests. Use constructor injection |
| `@Transactional` on controllers | Mixes HTTP and DB concerns; long transactions spanning serialisation |
| `@Transactional(readOnly = true)` everywhere "for performance" without measuring | Can help (Hibernate flush mode, replica routing), but it is not free and not a design |
| Catching `Exception` in the service and returning `null` / `Optional.empty()` | Swallows failures. Map exceptions at the adapter boundary instead |
| `static` utility classes with business rules (`OrderUtils.isValid`) | Rules without an owner. Put them on the aggregate or in a specification |
| A `common`/`shared` module that every service depends on, containing domain classes | Distributed monolith: every change forces coordinated releases |
