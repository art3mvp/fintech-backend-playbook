# Hexagonal-lite and incremental migration from layered

## 1. Hexagonal-lite: what it is

Most production Spring teams do not run "textbook" hexagonal everywhere. They keep the **dependency rule** for the parts with business rules and drop the ceremony elsewhere. A typical `order-service` in that style:

```
com.acme.invest.order
├── placement                         ← feature package (package-by-feature)
│   ├── Order.java                    rich aggregate (may or may not carry JPA annotations, decided explicitly)
│   ├── Money.java, Isin.java ...     value objects
│   ├── OrderPlaced.java              domain event
│   ├── PlaceOrderService.java        concrete use-case class (no inbound-port interface)
│   ├── BuyingPowerPort.java          port: external system
│   ├── ReferencePricePort.java       port: external system
│   ├── OrderRepository.java          port: rich aggregate persistence
│   ├── OrderEventPublisher.java      port: delivery guarantee may change (outbox)
│   └── web/OrderController.java      adapter, same feature
├── history                           ← query side (CQRS-lite): no aggregate, no ports
│   ├── OrderHistoryController.java
│   └── OrderHistoryQueries.java      JdbcClient / Spring Data projections -> DTOs
├── infrastructure                    ← adapters shared by features
│   ├── persistence/ (JPA entity + adapter, or none if Order is annotated)
│   ├── portfolio/PortfolioBuyingPowerAdapter.java
│   ├── pricing/PricingReferencePriceAdapter.java
│   └── messaging/OutboxOrderEventPublisher.java
└── config/
```

Rules it keeps:
1. The domain does not import web, Kafka or HTTP-client types. ArchUnit enforces this.
2. External systems are always behind a port owned by the core.
3. Business rules live on the aggregate and value objects.
4. Read screens skip the domain (CQRS-lite).

Rules it relaxes, deliberately:
- **No inbound-port interface** when the only caller is one controller. The concrete `PlaceOrderService` *is* the use case. Add the interface if a second driver appears (a Kafka command consumer, batch) or if you want to mock it in controller slice tests.
- **JPA annotations on the aggregate may be accepted** if the table maps 1:1 to the aggregate. Use field access, a `protected` no-arg constructor and no setters. You lose some purity and save a mapper. Revisit when the shapes diverge.
- **`@Transactional` on the use-case class** instead of a `UnitOfWork` port.
- **Package-by-feature over package-by-layer.** Everything about "placement" is in one place, and package-private visibility does real work (the adapter cannot be called from another feature).

```mermaid
flowchart LR
    subgraph feature["feature: placement"]
        C["OrderController"] --> S["PlaceOrderService"]
        S --> A["Order (rich)"]
        S --> P1(["BuyingPowerPort"])
        S --> P2(["OrderRepository"])
        S --> P3(["OrderEventPublisher"])
    end
    subgraph feature2["feature: history (query side)"]
        HC["OrderHistoryController"] --> HQ["OrderHistoryQueries<br/>(JdbcClient -> DTO)"]
    end
    subgraph infra["infrastructure"]
        I1["PortfolioBuyingPowerAdapter"] -.implements.-> P1
        I2["JPA adapter"] -.implements.-> P2
        I3["Outbox publisher"] -.implements.-> P3
    end
```

---

## 2. Decision guide

```mermaid
flowchart TD
    Q1{"Does the service DECIDE things?<br/>(state machine, limits, eligibility, fees)"}
    Q1 -- "No, mostly moves data" --> L["Layered + package-by-feature<br/>+ 2 ArchUnit rules"]
    Q1 -- Yes --> Q2{"Several entry points or<br/>infrastructure likely to change?"}
    Q2 -- No --> LITE["Hexagonal-lite<br/>rich domain, ports for external systems"]
    Q2 -- Yes --> Q3{"Several teams / long-lived core service?"}
    Q3 -- No --> FULL["Hexagonal in packages<br/>+ ArchUnit"]
    Q3 -- Yes --> MOD["Hexagonal + module split<br/>(Maven/Gradle) + ArchUnit"]
```

---

## 3. Migrating layered → hexagonal incrementally

A big-bang rewrite freezes features for weeks and usually stalls halfway. Migrate **one use case at a time**, starting where the pain is: the use case with the most rules, bugs or churn. Every step below is independently shippable and keeps the tests green.

### Step 0: Make the current state visible and stop it getting worse

- Add ArchUnit rules that describe the **target**, wrapped in `FreezingArchRule.freeze(...)`. Today's violations are recorded in a violation store (commit it), and only **new** violations fail the build. As you migrate, the store shrinks.
- Add characterisation tests around the use case you will migrate: `@SpringBootTest` + Testcontainers, asserting HTTP responses, rows written and messages produced. These protect behaviour while the internals move.

```java
@ArchTest
static final ArchRule no_new_entity_leaks = FreezingArchRule.freeze(
        noClasses().that().resideInAPackage("..controller..")
                .should().dependOnClassesThat().areAnnotatedWith(Entity.class));
```

### Step 1: Stop the service depending on the web layer

Give the service its own input and output types (`PlaceOrderCommand`, `PlaceOrderResult`), and map from the request DTO in the controller. This removes the upward dependency that [`LayeredArchitectureTest`](snippets/layered/src/test/java/com/acme/invest/order/architecture/LayeredArchitectureTest.java) flags. It is cheap and has no risk.

### Step 2: Introduce value objects at the edges

Replace `String isin`, `BigDecimal amount + String currency` and `UUID id` with `Isin`, `Money` and `OrderId` in the service signatures. Validation moves into constructors, and a whole class of bugs (swapped arguments, cross-currency arithmetic) disappears. Spring Data can still persist the entity; convert at the repository call, or use JPA `@Embeddable`/`AttributeConverter` if the entity stays the model for now.

### Step 3: Put external systems behind ports (best value for effort)

Create `BuyingPowerPort` and `ReferencePricePort` in the service's package, and turn `PortfolioClient`/`PricingClient` into adapters that implement them and translate DTOs to value objects. Benefits right away:
- service tests replace HTTP-DTO mocks with simple stubs,
- portfolio's API changes touch one class (the anti-corruption layer),
- resilience (timeouts, retries, circuit breaker) has a natural home.

### Step 4: Move rules into the model

Move the `if`s from `OrderService` into the entity: `newOrder(...)` with invariants, `validate(...)`, `cancel()` and legal transitions in `OrderStatus`. Remove public setters for status. At this point you can still keep the JPA annotations on the entity (rich entity, hexagonal-lite). Unit tests for the rules now need no Spring and no mocks.

```java
// before (service)
if (req.type() == LIMIT && req.limitPrice() == null) throw ...;
order.setStatus(VALIDATED);

// after (aggregate)
var order = Order.newOrder(...);      // throws InvalidOrderException
order.validate(buyingPower, refPrice, now);   // enforces NEW -> VALIDATED, raises OrderPlaced
```

### Step 5: Put event publishing behind a port, then fix delivery

Introduce `OrderEventPublisher`. The first adapter can wrap the existing `ApplicationEventPublisher`/`KafkaTemplate` path. Then switch the adapter to the transactional outbox without touching the use case. This is often the step that justifies the whole migration to the business, because it fixes lost or ghost events.

### Step 6: Split the persistence model (only for the core aggregate, only if needed)

If the table shape and the behaviour shape have diverged, or Hibernate requirements are distorting the domain (setters, no-arg constructors, lazy proxies in business logic), introduce `OrderJpaEntity` + mapper + `OrderPersistenceAdapter`. Use the `@DataJpaTest` + Testcontainers round-trip test to prove the mapping. Leave simpler aggregates annotated.

### Step 7: Extract the use case and wire it explicitly

Rename the slimmed service method into `PlaceOrderService` (one class per use case), add `PlaceOrderUseCase` if more than one driver needs it, and move wiring decisions into a configuration class. Unfreeze the ArchUnit rule for this package once it has no violations.

### Step 8: Repeat for the next use case; move the query side to CQRS-lite

`cancelOrder` and `amendOrder` reuse the aggregate and ports, so they migrate much faster than the first one. List and search endpoints move to direct query classes and never touch the aggregate.

```mermaid
flowchart LR
    s0["0. Freeze rules +<br/>characterisation tests"] --> s1["1. Service-owned<br/>command/result"] --> s2["2. Value objects"] --> s3["3. Ports for<br/>external systems"] --> s4["4. Rules into<br/>the model"] --> s5["5. Event port<br/>→ outbox"] --> s6["6. Split JPA entity<br/>(if needed)"] --> s7["7. Use-case class +<br/>explicit wiring"] --> s8["8. Next use case;<br/>CQRS-lite reads"]
```

**What to say about the order of steps:** steps 1 to 3 give most of the benefit (testability, decoupling from downstream APIs) at the lowest cost. Steps 4 and 5 fix correctness (invariants, event delivery). Step 6 is optional and should be driven by real friction, not by purity.

---

## 4. Checklist for reviewing a "hexagonal" pull request

- [ ] Does the domain package import anything outside `java.*` and the domain itself?
- [ ] Do ports speak domain language (no `Pageable`, `ProducerRecord`, `ResponseEntity`, JPA entities)?
- [ ] Is every business `if` in the domain, with the application service only orchestrating?
- [ ] Are remote calls outside the DB transaction?
- [ ] Is the event delivery guarantee explicit (outbox or after-commit, with the gap documented)?
- [ ] Do the API DTOs and Kafka messages have their own types, separate from domain and entity?
- [ ] Are there domain unit tests without Spring, and a slice test for each new adapter?
- [ ] Do the ArchUnit rules still pass, with no new frozen violations?
- [ ] Is any new port justified (external system, a likely swap, or real test value), or is it ceremony?
