# 02 · Spring Boot architecture: layered MVC vs hexagonal (ports and adapters)

## What you must be able to say

1. Layered (controller → service → repository) organises code by **technical role**; hexagonal organises it around a **framework-free core** that declares *ports* (interfaces), with *adapters* (web, JPA, Kafka, HTTP clients) plugged in from the outside.
2. The single rule that defines hexagonal is **dependency direction**: every source dependency points inwards, towards the domain. The domain never imports Spring, JPA or Kafka.
3. What you buy: business rules testable in milliseconds without Spring or mocks, infrastructure you can swap (direct Kafka ↔ transactional outbox) without touching use cases, and boundaries you can enforce with ArchUnit or modules. What you pay: about 2–3× the files, mapping code at every boundary, and a slower start.
4. Hexagonal pays off when the domain has real rules and a long life (an order lifecycle, buying power, fees, multi-country). It is over-engineering for CRUD, thin proxies, and short-lived services. "Hexagonal-lite" (package-by-feature, a rich domain, ports only where they help) is the usual sweet spot.
5. Boundaries that are not enforced erode, so enforce them: ArchUnit tests, a Maven/Gradle module split, or Spring Modulith for module-level rules in a modular monolith.

---

## Contents

- [1. The use case both versions implement](#1-the-use-case-both-versions-implement)
- [2. Layered MVC](#2-layered-mvc-controller--service--repository)
- [3. Hexagonal (ports and adapters)](#3-hexagonal-ports-and-adapters)
- [4. The same use case, side by side](#4-the-same-use-case-side-by-side)
- [5. Comparison table and when each wins](#5-comparison-table-and-when-each-wins)
- [6. When hexagonal is over-engineering and the pragmatic middle ground](#6-when-hexagonal-is-over-engineering-and-the-pragmatic-middle-ground)
- [7. Enforcing boundaries](#7-enforcing-boundaries)
- [8. Testing implications](#8-testing-implications)
- [9. Related concepts](#9-related-concepts-short-version)
- [10. Design patterns that actually show up](#10-design-patterns-that-actually-show-up)
- [11. Common mistakes / red flags](#11-common-mistakes--red-flags)
- [12. Interview questions](#12-interview-questions)
- [13. Explain it in 60 seconds](#13-explain-it-in-60-seconds)
- [File index](#file-index)

Companion documents:
- [`related-concepts.md`](related-concepts.md): clean/onion architecture, DDD tactical patterns, anemic vs rich model, CQRS, modular monolith vs microservices.
- [`patterns.md`](patterns.md): Strategy, Factory, Template Method, Decorator, Adapter, Observer, Builder, Specification, plus anti-patterns.
- [`migration-and-hexagonal-lite.md`](migration-and-hexagonal-lite.md): the pragmatic middle ground and how to move from layered to hexagonal step by step.

---

## 1. The use case both versions implement

`order-service` of Acme Invest, `POST /api/v1/accounts/{accountId}/orders`:

1. **Validate** the request: syntax (ISIN format, positive quantity) and business rules (a LIMIT order needs a price, a MARKET order must not have one).
2. **Check buying power**: a BUY needs enough cash for the estimated notional (limit × qty, or ask × 1.05 buffer × qty for MARKET). A SELL needs enough sellable units. The data comes from `portfolio-service` and `pricing-service`.
3. **Persist** the order as `VALIDATED` (lifecycle `NEW → VALIDATED → ROUTED → …`).
4. **Publish `OrderPlaced`** to Kafka topic `orders.v1`, keyed by `accountId`.

Both versions expose the same HTTP contract and use the same table. Only the internal structure differs, so the comparison stays fair.

> One honest caveat applies to both versions. "Check buying power, then place" is a **check-then-act race**: two concurrent orders can both pass the check. In production, `portfolio-service` must **reserve** cash or units atomically (consuming `OrderPlaced`, or through a synchronous reserve call), and the order is rejected if the reservation fails. The architecture style does not change this; it only changes where you write the code.

---

## 2. Layered MVC (controller → service → repository)

### Package tree ([`snippets/layered`](snippets/layered/src/main/java/com/acme/invest/order))

```
com.acme.invest.order
├── OrderServiceApplication.java
├── controller
│   ├── OrderController.java            @RestController, calls OrderService (a concrete class)
│   └── dto
│       ├── PlaceOrderRequest.java      uses OrderEntity.Side / OrderType enums
│       └── OrderResponse.java          built from OrderEntity
├── service
│   └── OrderService.java               @Service @Transactional: all rules + orchestration
├── repository
│   └── OrderRepository.java            extends JpaRepository<OrderEntity, UUID>
├── entity
│   └── OrderEntity.java                @Entity, anemic (getters/setters only)
├── client
│   ├── PortfolioClient.java            RestClient wrapper, returns portfolio's DTO
│   └── PricingClient.java
├── messaging
│   ├── OrderPlacedEvent.java           Spring application event AND Kafka payload
│   └── OrderEventKafkaPublisher.java   @TransactionalEventListener(AFTER_COMMIT) -> KafkaTemplate
├── exception
│   ├── BusinessRuleException.java
│   └── GlobalExceptionHandler.java
└── config
    └── AppConfig.java
```

### Shape and dependency direction

```mermaid
flowchart TD
    C["controller<br/>OrderController + DTOs"] --> S["service<br/>OrderService<br/>(rules + orchestration)"]
    S --> R["repository<br/>OrderRepository (Spring Data)"]
    S --> CL["client<br/>PortfolioClient / PricingClient"]
    S --> EV["ApplicationEventPublisher"]
    R --> E["entity<br/>OrderEntity (@Entity, anemic)"]
    S --> E
    C --> E
    EV -.after commit.-> K["messaging<br/>OrderEventKafkaPublisher -> orders.v1"]
    S -. "imports controller.dto (upward!)" .-> C
    DB[("PostgreSQL")]
    R --> DB
```

Dependencies flow **top to bottom, towards the database**. The persistence model (`OrderEntity`) sits at the bottom, yet every layer, the API included, depends on it. The dotted upward arrow is the most common erosion: the service accepts the controller's DTO.

### How it reads

[`OrderService.placeOrder`](snippets/layered/src/main/java/com/acme/invest/order/service/OrderService.java) is a **transaction script**. In one `@Transactional` method it runs the if-checks for LIMIT/MARKET, calls the pricing and portfolio clients, compares `BigDecimal`s, sets fields on a new `OrderEntity`, sets the status to `VALIDATED`, saves, and publishes a Spring event. A listener forwards the event to Kafka after commit.

**Strengths (real ones):**
- It is short. 14 files and about 340 lines of code for this use case, against 45 files and about 1,050 lines in the hexagonal version (the hexagonal count includes extras such as value objects, an outbox publisher and a state machine, but most of the gap is structural).
- Every Spring developer can read it on day one. The Spring guides teach this structure.
- Spring Data, Jackson and Bean Validation work directly on the types you have, with no mapping.

**Weaknesses (they show up later):**
- **Rules live in services, not in the model.** `setStatus` is public, so any other service can move a `NEW` order straight to `FILLED`. When `cancelOrder` and `amendOrder` arrive, the LIMIT/MARKET rules get copied or pulled into "helper" services.
- **The service knows everything**: web DTOs, JPA entities, HTTP-client DTOs and Spring events. Changing any of them touches the core logic.
- **Testing a rule means mocking the world**: see [`OrderServiceTest`](snippets/layered/src/test/java/com/acme/invest/order/service/OrderServiceTest.java), where 4 mocks verify interactions.
- **The transaction wraps the HTTP calls**, so a pooled DB connection is held while portfolio-service responds. This is fixable in layered too, but the style invites it.
- **The schema and the API are coupled**: the API request uses the entity's enums.

None of these is fatal for a small service. They grow with the number of use cases and rules.

---

## 3. Hexagonal (ports and adapters)

### Vocabulary (say these precisely)

| Term | Meaning | In the snippet |
|---|---|---|
| **Domain** | Business model and rules, plain Java | `Order`, `Money`, `Isin`, `OrderPlaced` |
| **Inbound / driving port** | What the application *offers*; called by the outside | `PlaceOrderUseCase` |
| **Outbound / driven port** | What the application *needs*; implemented by the outside | `OrderRepository`, `BuyingPowerPort`, `ReferencePricePort`, `OrderEventPublisher`, `UnitOfWork` |
| **Application service** | Implements an inbound port by orchestrating domain + outbound ports. No business rules | `PlaceOrderService` |
| **Driving adapter** | Translates an external trigger into a port call | `OrderController` (HTTP); a Kafka consumer would be another |
| **Driven adapter** | Implements an outbound port with a technology | `OrderPersistenceAdapter` (JPA), `KafkaOrderEventPublisher`, `OutboxOrderEventPublisher`, `PortfolioBuyingPowerAdapter` |
| **Composition root** | The only place that binds adapters to ports | `OrderServiceConfiguration` |

The term "hexagon" is a drawing convention, not a meaning. The idea is that the application has **sides (ports)**, and the technology plugs into them symmetrically. The UI is just another adapter, like the database.

### Package tree ([`snippets/hexagonal`](snippets/hexagonal/src/main/java/com/acme/invest/order))

```
com.acme.invest.order
├── OrderServiceApplication.java
├── domain                                   ← plain Java, no framework imports
│   ├── model
│   │   ├── Order.java                       aggregate root: invariants + state machine + events
│   │   ├── OrderStatus.java                 allowed transitions
│   │   ├── Money.java  Quantity.java  Isin.java  OrderId.java  AccountId.java   value objects
│   │   ├── BuyingPower.java  Side.java  OrderType.java
│   ├── event
│   │   ├── OrderEvent.java                  sealed interface
│   │   └── OrderPlaced.java                 domain event (not the Kafka message)
│   └── exception
│       └── OrderDomainException.java (+ InvalidOrder, InsufficientBuyingPower, InsufficientPosition, IllegalOrderState)
├── application                              ← plain Java, depends on domain only
│   ├── port
│   │   ├── in
│   │   │   ├── PlaceOrderUseCase.java       inbound port
│   │   │   ├── PlaceOrderCommand.java       input in domain types
│   │   │   └── PlaceOrderResult.java
│   │   └── out
│   │       ├── OrderRepository.java         outbound ports
│   │       ├── BuyingPowerPort.java
│   │       ├── ReferencePricePort.java
│   │       ├── OrderEventPublisher.java
│   │       ├── UnitOfWork.java              transaction boundary as a port
│   │       └── DownstreamUnavailableException.java
│   └── service
│       └── PlaceOrderService.java           orchestration only, no Spring annotations
├── adapter                                  ← Spring, JPA, Kafka, HTTP live only here
│   ├── in
│   │   └── web
│   │       ├── OrderController.java  PlaceOrderRequest.java  OrderResponse.java
│   │       ├── OrderWebMapper.java          DTO <-> command/result
│   │       └── OrderApiExceptionHandler.java domain exception -> 422 ProblemDetail
│   └── out
│       ├── persistence
│       │   ├── OrderJpaEntity.java          @Entity, package-private, never leaves the package
│       │   ├── SpringDataOrderJpaRepository.java
│       │   ├── OrderPersistenceMapper.java  domain <-> entity
│       │   ├── OrderPersistenceAdapter.java implements OrderRepository
│       │   └── TransactionTemplateUnitOfWork.java implements UnitOfWork
│       ├── messaging
│       │   ├── OrderPlacedMessageV1.java    versioned wire contract
│       │   ├── OrderEventMessageMapper.java
│       │   ├── KafkaOrderEventPublisher.java   direct send after commit
│       │   └── OutboxOrderEventPublisher.java  same-transaction outbox row
│       ├── portfolio
│       │   └── PortfolioBuyingPowerAdapter.java (anti-corruption layer for portfolio's API)
│       └── pricing
│           └── PricingReferencePriceAdapter.java
└── config
    └── OrderServiceConfiguration.java       composition root (@Bean wiring, adapter selection)
```

Supporting files: [`application.yaml`](snippets/hexagonal/src/main/resources/application.yaml) and the Flyway migration [`V1__create_orders_and_outbox.sql`](snippets/hexagonal/src/main/resources/db/migration/V1__create_orders_and_outbox.sql).

### Shape

```mermaid
flowchart LR
    subgraph driving["Driving side"]
        HTTP["HTTP client"]
    end
    subgraph adaptersIn["Inbound adapters"]
        WEB["OrderController<br/>+ OrderWebMapper"]
    end
    subgraph core["Application core (plain Java)"]
        direction TB
        IN(["PlaceOrderUseCase<br/>(inbound port)"])
        SVC["PlaceOrderService"]
        subgraph dom["Domain"]
            ORD["Order aggregate<br/>Money, Isin, OrderPlaced"]
        end
        OUT1(["OrderRepository"])
        OUT2(["BuyingPowerPort"])
        OUT3(["ReferencePricePort"])
        OUT4(["OrderEventPublisher"])
        OUT5(["UnitOfWork"])
        IN --- SVC
        SVC --> ORD
        SVC --> OUT1 & OUT2 & OUT3 & OUT4 & OUT5
    end
    subgraph adaptersOut["Outbound adapters"]
        JPA["OrderPersistenceAdapter<br/>OrderJpaEntity"]
        PF["PortfolioBuyingPowerAdapter"]
        PR["PricingReferencePriceAdapter"]
        OBX["OutboxOrderEventPublisher<br/>or KafkaOrderEventPublisher"]
        TX["TransactionTemplateUnitOfWork"]
    end
    HTTP --> WEB --> IN
    JPA -. implements .-> OUT1
    PF -. implements .-> OUT2
    PR -. implements .-> OUT3
    OBX -. implements .-> OUT4
    TX -. implements .-> OUT5
    JPA --> DB[("PostgreSQL")]
    OBX --> DB
    OBX -. relay .-> KAFKA[["Kafka orders.v1"]]
    PF --> PS["portfolio-service"]
    PR --> PRS["pricing-service"]
```

### The dependency rule (the part that matters)

```mermaid
flowchart TB
    subgraph L["Layered: dependencies point DOWN to persistence"]
        direction TB
        lc[controller] --> ls[service] --> lr[repository] --> le["entity (JPA)"]
    end
    subgraph H["Hexagonal: dependencies point IN to the domain"]
        direction TB
        hw["adapter.in.web"] --> ha["application<br/>(ports + services)"]
        hp["adapter.out.persistence"] --> ha
        hm["adapter.out.messaging"] --> ha
        ha --> hd["domain"]
        hp --> hd
        hm --> hd
        hw --> hd
        cfg["config (composition root)"] --> hw & hp & hm & ha
    end
```

The key move is **dependency inversion** at the outbound side. In layered, the service *calls* the repository, so it depends on it. In hexagonal, the service still *calls* `OrderRepository`, but that interface is **owned by the application**, and the JPA adapter *implements* it. Control flows outwards (service → adapter → DB), but the source-code dependency points inwards (adapter → port). This is why the core compiles and runs its tests without any adapter.

### Request flow

```mermaid
sequenceDiagram
    autonumber
    participant API as OrderController (adapter.in.web)
    participant UC as PlaceOrderService
    participant PR as ReferencePricePort
    participant BP as BuyingPowerPort
    participant O as Order (aggregate)
    participant UoW as UnitOfWork
    participant Repo as OrderRepository
    participant Pub as OrderEventPublisher
    API->>UC: placeOrder(PlaceOrderCommand)
    UC->>O: Order.newOrder(...) (creation invariants)
    opt MARKET order
        UC->>PR: referencePrice(isin, side)
    end
    UC->>BP: buyingPowerFor(account, isin, ccy)
    Note over UC,BP: remote calls happen BEFORE the DB transaction
    UC->>O: validate(buyingPower, refPrice, now)
    O-->>UC: VALIDATED + OrderPlaced raised (or domain exception)
    UC->>UoW: inTransaction
    activate UoW
    UoW->>Repo: save(order)
    UoW->>Pub: publish(OrderPlaced) (outbox row, same tx)
    deactivate UoW
    UC-->>API: PlaceOrderResult
    API-->>API: 201 Created + Location
```

---

## 4. The same use case, side by side

| Concern | Layered | Hexagonal |
|---|---|---|
| Where "LIMIT needs a price" lives | `if` in `OrderService` | `Order.newOrder` factory, so every use case gets it for free |
| Where "enough buying power" lives | `if` in `OrderService` comparing client-DTO `BigDecimal`s | `Order.validate(BuyingPower, Money)`, using value objects with currency checks |
| Status transitions | `setStatus(VALIDATED)`, anything allowed | `OrderStatus.canTransitionTo`, illegal moves throw |
| What the core imports | DTOs, `@Entity`, RestClient DTOs, Spring events, `@Transactional` | Only `domain` types and `java.*` |
| Talking to portfolio-service | `PortfolioClient` DTO used directly in logic | `BuyingPowerPort`; adapter translates the JSON into `BuyingPower` (anti-corruption layer) |
| Persistence model | `OrderEntity` is the model | `OrderJpaEntity` (package-private) + mapper; `Order` has no annotations |
| Transaction | `@Transactional` around everything, HTTP calls included | `UnitOfWork` port around save + publish only |
| Event delivery | Spring event → `@TransactionalEventListener(AFTER_COMMIT)` → Kafka | `OrderEventPublisher` port; outbox or direct-Kafka adapter selected by property |
| Wire contract | Internal event record reused as the Kafka payload | `OrderPlacedMessageV1` (versioned, strings for amounts) mapped from the domain event |
| Error → HTTP | `BusinessRuleException` + global handler; `RestClientException` handled in web | Domain exceptions carry a `code()`; adapter-neutral `DownstreamUnavailableException` |
| Wiring | Component scan | Explicit `@Bean`s in the composition root for anything with a choice |
| Unit test of a rule | Mockito for 4 collaborators | `new Order(...)`, no mocks ([`OrderTest`](snippets/hexagonal/src/test/java/com/acme/invest/order/domain/model/OrderTest.java)) |

Two details deserve explanation in an interview:

- **Swapping event delivery without touching the use case.** [`KafkaOrderEventPublisher`](snippets/hexagonal/src/main/java/com/acme/invest/order/adapter/out/messaging/KafkaOrderEventPublisher.java) sends after commit. It avoids "ghost" events for rolled-back orders but can lose an event if the JVM dies between commit and send. [`OutboxOrderEventPublisher`](snippets/hexagonal/src/main/java/com/acme/invest/order/adapter/out/messaging/OutboxOrderEventPublisher.java) writes the event to an `outbox_event` table **in the same transaction** as the order, and a relay ships it later (at-least-once delivery). [`OrderServiceConfiguration`](snippets/hexagonal/src/main/java/com/acme/invest/order/config/OrderServiceConfiguration.java) picks one with `acme.orders.events.delivery`. `PlaceOrderService` is identical in both cases. This is the clearest concrete payoff of a port.
- **The transaction boundary as a port.** [`UnitOfWork`](snippets/hexagonal/src/main/java/com/acme/invest/order/application/port/out/UnitOfWork.java) keeps Spring out of the application layer and makes it obvious that only save + publish are atomic. The pragmatic alternative, `@Transactional` on the application service, is also legitimate. Many teams accept the `spring-tx` dependency in that one layer. Say which one you chose and why.

---

## 5. Comparison table and when each wins

| Dimension | Layered MVC | Hexagonal |
|---|---|---|
| **Coupling** | Core logic coupled to JPA entities, web DTOs, client DTOs. Changing the schema or a downstream API touches business code | Core coupled only to its own ports. Technology changes stay inside one adapter |
| **Testability** | Service tests need mocks for every collaborator and verify interactions. Rules are not testable in isolation | Domain: plain unit tests. Use cases: fast tests with in-memory fakes. Adapters: slice tests. Each layer tests one concern |
| **Speed of delivery** | Fastest at the start: fewer files, no mapping, Spring Data on the model | Slower for the first use cases. Often faster later because rules are reused and changes are local |
| **Boilerplate / mapping cost** | Minimal. The entity is the model and sometimes, wrongly, the API | Real: DTO↔command, domain↔entity, domain event↔message. About 3× the files in this example. MapStruct reduces typing, not concepts |
| **Onboarding** | Familiar to every Spring developer | Requires learning the vocabulary and the rules. Without enforcement, newcomers put things in the wrong place |
| **Framework lock-in** | High. Spring, JPA and Jackson annotations live on the core model | Low at the core: you could move from Spring MVC to a Kafka consumer, or from JPA to JDBC/DynamoDB, by writing an adapter. Note that replacing Spring entirely is rarely the goal; isolating **change** is |
| **Transaction and consistency design** | Implicit (`@Transactional` everywhere) | Explicit (UnitOfWork or `@Transactional` on use cases only), which makes dual-write problems visible |
| **Performance** | Same. Mapping cost is negligible next to I/O | Same. Watch for N+1 when mapping aggregates, as in layered |
| **Fits best** | CRUD, admin back-offices, BFFs, thin proxies, prototypes, short-lived or small services, teams new to Spring | Rich domain rules, long-lived core services (orders, payments, ledgers), several entry points (REST + Kafka + batch), infrastructure likely to change, regulated logic that needs exhaustive tests |

**Rules of thumb:**
- Count the **business rules**, not the endpoints. If the service mostly moves data between HTTP and a table, use layered. If it decides things (eligibility, limits, state machines, fees), protect those decisions in a domain core.
- Count the **entry points and the infrastructure that may change**. REST today, Kafka commands tomorrow, a nightly batch after that: the inbound ports pay off. Direct Kafka now, outbox later, DynamoDB for reads: the outbound ports pay off.
- Count the **lifetime**. A two-month experiment does not need ports. A 10-year order engine does.

---

## 6. When hexagonal is over-engineering and the pragmatic middle ground

Hexagonal is over-engineering when:
- **There is no domain logic.** The "domain model" would be a copy of the entity with getters, and every use case is `load → map → save`. You pay for mapping and get nothing back.
- **Ports have exactly one implementation, and always will, with no testing benefit.** Typical examples are an interface for a `Clock` wrapper, or a `UserQueryPort` for a read-only screen.
- **The team does not enforce the rules.** You get the cost of the structure without its guarantees (packages called `port` that import JPA).
- **Read models are forced through aggregates.** Listing 500 orders in a history screen does not need `Order` aggregates. Query the database directly (see CQRS in [`related-concepts.md`](related-concepts.md)).
- **Splitting the code into 4 Maven modules for a 3-endpoint service.** Build-level enforcement is great for a core service and noise for a small one.

**Hexagonal-lite**, the pragmatic middle ground most mature Spring teams end up with:
1. **Package by feature first** (`order/`, `portfolio/`, `pricing/`), layers second, inside each feature.
2. **A rich domain model** for the parts with rules (aggregate, value objects, domain events), with no JPA annotations, *or* with JPA annotations accepted on the domain as a deliberate trade-off if mapping hurts more than it helps.
3. **Ports only where they buy something**: external systems (other services, Kafka, the clock) and the repository of rich aggregates. No inbound-port interface for every use case if there is only the controller calling it; a concrete use-case class is fine.
4. **CQRS-lite**: commands go through the domain; queries go straight from controller to a read repository or projection.
5. **ArchUnit rules from day one**, even just two: "domain does not import Spring/JPA" and "controllers do not touch repositories".

Details and an incremental migration path (layered → hexagonal without a big-bang rewrite): [`migration-and-hexagonal-lite.md`](migration-and-hexagonal-lite.md).

---

## 7. Enforcing boundaries

Package names are a convention, and conventions erode. This happens faster with time pressure and with AI-generated code, which takes the shortest path to compile. Three levels of enforcement, from cheapest to strongest:

### 7.1 ArchUnit (tests)

[`HexagonalArchitectureTest`](snippets/hexagonal/src/test/java/com/acme/invest/order/architecture/HexagonalArchitectureTest.java) encodes:
- `onionArchitecture()`: domain ← application ← adapters, and adapters never depend on each other. The composition root is ignored with `ignoreDependency`.
- The domain and the application layer do not import `org.springframework..`, `jakarta.persistence..`, Jackson or Kafka.
- `@Entity` classes live only in `adapter.out.persistence` and are not public.
- Inbound adapters depend on use-case interfaces, never on `application.service`.
- No cycles between adapter slices.

[`LayeredArchitectureTest`](snippets/layered/src/test/java/com/acme/invest/order/architecture/LayeredArchitectureTest.java) shows that layered apps benefit too. Run against the layered snippet, the test **deliberately fails**: `OrderService` imports `controller.dto`, an upward dependency. Use `FreezingArchRule.freeze(rule)` to adopt rules in a legacy codebase: existing violations are recorded, and only new ones fail the build.

ArchUnit's user guide currently lists version 1.5.1 with JUnit 4/5/6 support. Check for the current release. `withOptionalLayers(true)` on `onionArchitecture()` is used in the snippet because the domain-service layer is empty. Check that API against your ArchUnit version.

### 7.2 Build modules (compiler)

Split into `order-domain` (no dependencies), `order-application` (→ domain), `order-adapters` (→ application + Spring), and `order-bootstrap` (`@SpringBootApplication`, wiring, ArchUnit). With this split, "domain imports Spring" is a **compile error**, not a failing test. See [`snippets/build/maven`](snippets/build/maven/pom.xml) (with `maven-enforcer-plugin` `bannedDependencies` on the domain) and [`snippets/build/gradle`](snippets/build/gradle/settings.gradle.kts) (where `implementation` stops dependencies from leaking transitively).

Trade-off: more artifacts and slower IDE navigation, and it tempts people to create shared "common" modules. Worth it for core services with several teams; overkill for small services.

### 7.3 Spring Modulith (module boundaries inside a modular monolith)

Spring Modulith is an official Spring project, described as an opinionated toolkit for building domain-driven, modular Spring Boot applications. Verified status (December 2026):
- **2.0 went GA in November 2025.** Its baselines are **Spring Boot 4 and Spring Framework 7**. The 1.4 line is compiled against Boot 3.5, and 1.3 against Boot 3.4. **On Boot 3.5 use Modulith 1.4.x; on Boot 4 use 2.x.** Check the compatibility appendix before upgrading.
- It treats each direct sub-package of the main application package as an **application module**. `ApplicationModules.of(App.class).verify()` fails on cycles between modules and on access to another module's internal packages. If you declare `@ApplicationModule(allowedDependencies = …)`, it also fails on undeclared dependencies. If jMolecules ArchUnit is on the classpath, its DDD/architecture rules run too.
- `@ApplicationModuleListener` is shorthand for `@Async` + `@Transactional(propagation = REQUIRES_NEW)` + `@TransactionalEventListener`. The **Event Publication Registry** (starters for JPA, JDBC, MongoDB, Neo4j) stores publications so that incomplete ones can be resubmitted. **Event externalization** with `@Externalized("topic::key")` plus `spring-modulith-events-kafka` publishes selected events to Kafka. 2.0 also adds startup verification of the module structure and per-module Flyway migrations (see the release notes).

Snippet: [`snippets/modulith`](snippets/modulith/src/test/java/com/acme/invest/ModularityTests.java).

**How it relates to hexagonal.** Modulith enforces boundaries **between** business modules (order vs portfolio). Hexagonal ArchUnit rules enforce layers **inside** one module. They complement each other: a modular monolith whose `order` module is internally hexagonal is a very reasonable design.

---

## 8. Testing implications

### Test shape per architecture

```mermaid
flowchart LR
    subgraph Layered
        direction TB
        l1["@SpringBootTest + Testcontainers<br/>(many, slow)"]
        l2["Service tests with Mockito<br/>(verify interactions)"]
        l3["Few pure unit tests<br/>(little pure logic exists)"]
    end
    subgraph Hexagonal
        direction TB
        h1["Few @SpringBootTest end-to-end"]
        h2["Adapter slice tests<br/>@WebMvcTest / @DataJpaTest + Testcontainers"]
        h3["Use-case tests with fakes<br/>(state-based)"]
        h4["Many domain unit tests<br/>(no Spring, no mocks)"]
    end
```

| Level | What it proves | Tooling | Snippet |
|---|---|---|---|
| Domain unit | Invariants, state machine, money arithmetic | JUnit 5 + AssertJ, `new` only | [`OrderTest`](snippets/hexagonal/src/test/java/com/acme/invest/order/domain/model/OrderTest.java) |
| Use case with fakes | Orchestration: what gets stored or published, and when nothing does | Hand-written fakes, fixed `Clock` | [`PlaceOrderServiceTest`](snippets/hexagonal/src/test/java/com/acme/invest/order/application/service/PlaceOrderServiceTest.java), [`fakes/`](snippets/hexagonal/src/test/java/com/acme/invest/order/application/fakes) |
| Web slice | JSON contract, validation → 400, domain error → 422, Location header | `@WebMvcTest` + `@MockitoBean` on the **port** | [`OrderControllerWebMvcTest`](snippets/hexagonal/src/test/java/com/acme/invest/order/adapter/in/web/OrderControllerWebMvcTest.java) |
| Persistence slice | Mapping, NUMERIC scale, constraints, real Flyway migration | `@DataJpaTest` + Testcontainers PostgreSQL + `@ServiceConnection` | [`OrderPersistenceAdapterJpaTest`](snippets/hexagonal/src/test/java/com/acme/invest/order/adapter/out/persistence/OrderPersistenceAdapterJpaTest.java) |
| Architecture | Dependency rules | ArchUnit | [`HexagonalArchitectureTest`](snippets/hexagonal/src/test/java/com/acme/invest/order/architecture/HexagonalArchitectureTest.java) |
| End-to-end | Wiring, config, real Kafka/DB | `@SpringBootTest` + Testcontainers (Kafka, Postgres) | covered in the testing directory of this repo |

### Fakes vs mocks

- A **mock** (Mockito) is programmed per test and verifies **interactions** (`then(repo).should().save(any())`). It is good at the edges (the web slice mocks the use case) and for checking that something did *not* happen. It is brittle when overused, because tests break on refactors that keep the behaviour the same.
- A **fake** is a small working implementation (`InMemoryOrderRepository`). Tests assert on **state** ("an order with this id is stored, one `OrderPlaced` was published"). Fakes are reusable across all use-case tests and survive refactoring. The risk is that a fake drifts from the real adapter. Mitigate this with **contract tests**: run the same test suite against the fake and against the real adapter with Testcontainers.
- A **stub** returns canned data (`StubPrices`). It is used for read-only ports.

Hexagonal makes fakes natural, because ports are small interfaces you own. In layered code, faking `JpaRepository` (dozens of methods) is impractical, so teams default to mocks.

### Slice-test notes (Spring Boot 3.x)

- `@WebMvcTest(Controller.class)` loads MVC infrastructure, controllers, `@ControllerAdvice`, converters and filters. It does **not** load `@Component` beans, so `@Import` the mapper. Since Boot 3.4, `@MockBean` is deprecated in favour of Spring Framework's `@MockitoBean`. In Boot 4 the test-slice annotations moved packages; check the migration guide.
- `@DataJpaTest` is transactional and rolls back after each test. Call `flush()` + `clear()` to force real SQL. Use `@AutoConfigureTestDatabase(replace = NONE)` with Testcontainers, so you test against PostgreSQL rather than H2: dialect differences, `jsonb` and `CHECK` constraints are exactly what you want to catch.

---

## 9. Related concepts (short version)

Full treatment in [`related-concepts.md`](related-concepts.md).

| Concept | One-line difference from hexagonal |
|---|---|
| **Onion architecture** | Same dependency rule, drawn as concentric rings (domain model → domain services → application services → infrastructure/UI). It emphasises *layers inside the core* more than ports. |
| **Clean architecture** | Same rule again, with named rings (entities, use cases, interface adapters, frameworks & drivers) and explicit use-case input/output boundaries. Hexagonal, onion and clean are three drawings of one idea. |
| **DDD tactical patterns** | *What goes inside* the hexagon: aggregates, value objects, domain events, repositories, domain services. Hexagonal is *how the core is isolated*. Each is useful without the other. |
| **Anemic vs rich model** | Layered apps usually have anemic entities. Hexagonal only pays off with a rich model; with an anemic one you get mapping overhead and no benefit. |
| **CQRS** | Separate write model (aggregates, through ports) from read model (projections, direct queries). It fits naturally with hexagonal. Full CQRS with separate stores is rarely needed. |
| **Modular monolith vs microservices** | About *deployment and team boundaries*. Hexagonal is about *code inside one deployable*. A module in a modular monolith can be hexagonal internally and later extracted as a microservice. |

---

## 10. Design patterns that actually show up

Full write-up with code in [`patterns.md`](patterns.md). Snippets are in [`snippets/patterns`](snippets/patterns/src/main/java/com/acme/invest/order/patterns).

| Pattern | Acme Invest example | Spring's own use of it |
|---|---|---|
| Strategy | `OrderTypeValidator` per order type, `FeePolicy` per pricing plan | Injecting `List<Interface>` / `Map<String, Interface>` |
| Factory | `FeePolicyFactory`, `Order.newOrder`, `Money.of` | `@Bean` methods, `FactoryBean` |
| Template Method | `AbstractIdempotentEventHandler` (dedupe → handle → mark) | `JdbcTemplate`/`TransactionTemplate` are callback-based, a composition variant |
| Decorator | `TransactionTaxFeePolicy`, `CachingReferencePriceAdapter` | AOP proxies: `@Transactional`, `@Cacheable`, `@Retryable` |
| Adapter | Every class in `adapter.out.*` | `HandlerAdapter`, message converters |
| Observer | `@EventListener`, `@TransactionalEventListener(AFTER_COMMIT)` | `ApplicationEventPublisher`, Modulith `@ApplicationModuleListener` |
| Builder | `OrderTestDataBuilder` | `RestClient.builder()`, `UriComponentsBuilder`, MockMvc builders |
| Specification | `TradingEligibility.canTrade()`; Spring Data JPA `Specification` for search | `JpaSpecificationExecutor` |

Anti-patterns covered: the god service, JPA entities leaking through the API, transaction script everywhere, plus a few Spring-specific ones (self-invocation bypassing proxies, `@Transactional` on private methods, `open-in-view`).

---

## 11. Common mistakes / red flags

1. **"Hexagonal" packages with an anemic domain.** `domain/Order.java` has only getters and setters, and all `if`s live in the "use case". You pay the mapping cost and get no protected rules.
2. **`@Entity` on the domain model while claiming the domain is framework-free.** It can be a legitimate trade-off, but then say so. Do not claim isolation you do not have.
3. **Ports shaped like the technology.** `OrderRepository.findAll(Pageable)` or `EventPublisher.send(ProducerRecord)` are not ports, just renamed Spring APIs. Ports speak the domain language.
4. **Adapters calling adapters** (web adapter imports the Kafka adapter's exception). Shared contracts belong in the application layer.
5. **Inbound port interface + single impl + single caller, for every CRUD screen.** This is ceremony. Use ports where there is a reason.
6. **Business rules in controllers or in `@Valid` annotations.** `@Valid` is for syntax. "Enough buying power" is a domain decision.
7. **Transactions around remote calls.** This holds pool connections during slow HTTP calls. Fetch first, then open a short transaction.
8. **Publishing to Kafka inside the DB transaction without an outbox.** This gives ghost events on rollback and lost events on a crash. Know the outbox pattern.
9. **Reusing the domain event or the JPA entity as the Kafka/API contract.** A rename in the code becomes a breaking change for other teams.
10. **`@TransactionalEventListener` without a transaction.** The event is silently dropped unless `fallbackExecution = true`.
11. **Mock-everything tests that verify call order.** They break on every refactor and prove little about behaviour.
12. **No enforcement.** Boundaries without ArchUnit, modules or Modulith last until the next deadline.
13. **Big-bang rewrite into hexagonal.** Migrate one use case at a time, starting where rules hurt most.
14. **`double` anywhere near money**, or arithmetic on `Money` with different currencies without an explicit FX step.

---

## 12. Interview questions

**1. What is the difference between layered and hexagonal architecture in one sentence?**
Layered organises code by technical role, with dependencies flowing down to persistence. Hexagonal puts a framework-free core in the middle, with every dependency pointing inwards: the core declares ports, and infrastructure adapters implement or call them.

**2. What is a port, and what is the difference between inbound and outbound ports?**
A port is an interface owned by the application, expressed in domain terms. An inbound (driving) port is what the application offers, for example `PlaceOrderUseCase`; adapters such as a controller call it. An outbound (driven) port is what the application needs, for example `OrderRepository` or `BuyingPowerPort`; adapters such as JPA or a REST client implement it.

**3. How does hexagonal relate to the Dependency Inversion Principle?**
It is DIP applied systematically at the boundaries. The use case calls the repository at runtime, but the source dependency is reversed: the interface lives in the core and the JPA adapter depends on it. High-level policy does not depend on low-level details.

**4. Isn't hexagonal just "add an interface for every class"?**
No. The value is in who owns the interface and which direction dependencies point, not in the number of interfaces. An interface in the persistence package that the service imports achieves nothing. Ports should exist where they isolate change or enable fast tests, mainly at external systems.

**5. Where do you put `@Transactional` in a hexagonal application?**
There are two defensible options. One is on the application service, accepting a `spring-tx` dependency in that layer. The other is a `UnitOfWork`/`TransactionTemplate` port implemented in an adapter. Either way, the boundary goes around the use case's writes, not around remote calls, and never in the domain.

**6. Should JPA annotations be on the domain model?**
Purist answer: no. A separate `@Entity` plus mapper keeps Hibernate's needs (no-arg constructors, mutable fields, proxies) out of the domain, and lets the schema evolve independently. Pragmatic answer: for simple aggregates, annotating the domain class is acceptable if done deliberately, especially with field access and no setters. I decide by how much the table shape differs from the behaviour shape.

**7. How do you test the domain and the use case without Spring?**
Domain: create aggregates with `new`/factories and assert outcomes; there are no mocks because there are no dependencies. Use case: construct the service with in-memory fakes for its ports and a fixed `Clock`, then assert on state (stored order, published events). Both run in milliseconds. Adapters get slice tests against real infrastructure.

**8. Fakes or mocks?**
Fakes for ports the use cases depend on: state-based, reusable, robust to refactoring, ideally contract-tested against the real adapter. Mocks at the edges (mocking the use case in a controller slice test) and for "must not be called" checks. Avoid verifying call order on internal collaborators.

**9. How do you enforce the architecture?**
ArchUnit rules in the test suite (`onionArchitecture()`, no Spring in domain, entities not leaving the adapter), `FreezingArchRule` for legacy code, optionally a Maven/Gradle module split so violations do not compile, and Spring Modulith `verify()` for boundaries between business modules.

**10. When would you not use hexagonal?**
CRUD services, BFFs, thin proxies, prototypes and short-lived services: anywhere there are no domain rules to protect. There, the mapping overhead is pure cost. I would still keep package-by-feature and a couple of ArchUnit rules.

**11. How would you migrate an existing layered service?**
Incrementally, use case by use case. Add ArchUnit with freeze. Move rules from the service into the entity or value objects. Introduce ports for external calls first (the cheapest, most valuable step). Then split the JPA entity from the domain model for the core aggregate only. Use the strangler approach inside the codebase; no big-bang rewrite.

**12. What is an anti-corruption layer, and where is it in this design?**
A translation layer that stops another model's concepts from leaking into yours. Here, `PortfolioBuyingPowerAdapter` turns portfolio-service's JSON into our `BuyingPower` value object, so a change in their API touches one class.

**13. How do domain events differ from integration events?**
A domain event (`OrderPlaced` record) is an in-process fact in domain types. An integration event (`OrderPlacedMessageV1`) is a versioned, serialisable contract for other services. Mapping between them lets the domain refactor freely and lets the wire contract evolve under compatibility rules.

**14. How do you guarantee that the order row and the Kafka event are consistent?**
Use a transactional outbox: write the event to an outbox table in the same DB transaction, and have a relay (poller or CDC such as Debezium) publish it. This gives at-least-once delivery, so consumers deduplicate by `eventId`. Publishing after commit alone can lose events; publishing inside the transaction can emit events for rolled-back orders. In hexagonal, this is just a different `OrderEventPublisher` adapter.

**15. Hexagonal vs clean vs onion?**
They share the same core rule: dependencies point towards the domain. Onion emphasises concentric layers inside the core. Clean names the rings and formalises use-case boundaries. Hexagonal emphasises symmetric ports and adapters for every external actor. In practice, Spring projects mix the vocabulary.

**16. How does Spring Modulith fit with hexagonal?**
Modulith enforces boundaries **between** modules of a modular monolith (no cycles, no access to internals, event-based integration with a persistent publication registry). Hexagonal structures the inside of one module. You can use both. Modulith 2.x targets Boot 4; on Boot 3.5 the matching line is 1.4.x.

**17. Does hexagonal make the application slower?**
Not measurably. Object mapping costs microseconds next to milliseconds of I/O. The real performance risks (N+1 queries, chatty remote calls, long transactions) exist in both styles. Hexagonal tends to make them more visible because the boundaries are explicit.

**18. Where does input validation go?**
Syntax at the edge (Bean Validation on the request DTO, value-object constructors such as `Isin`). Business rules in the domain (`Order.newOrder`, `Order.validate`). Cross-aggregate or external checks are orchestrated by the use case, which fetches data through ports and lets the aggregate decide.

---

## 13. Explain it in 60 seconds

> "In a layered Spring app you have controller, service, repository, and the JPA entity is your model. It's fast to build and everyone knows it, but business rules end up as `if`s in services that depend on web DTOs, entities and HTTP clients at once. That gets hard to test and hard to change.
>
> Hexagonal flips the dependencies. The core, which is the domain model plus use cases, is plain Java and declares ports: interfaces like `PlaceOrderUseCase` coming in, and `OrderRepository`, `BuyingPowerPort` and `OrderEventPublisher` going out. Spring MVC, JPA, Kafka and REST clients are adapters that plug into those ports, and one configuration class wires them together.
>
> The payoff is concrete. I can unit-test 'enough buying power' with a plain `new Order(...)`, and I swapped direct Kafka publishing for a transactional outbox by changing one adapter, without touching the use case. The cost is more files and mapping at each boundary, so I use it for services with real rules, like orders, and stay layered or 'hexagonal-lite' for CRUD. Either way, I enforce the boundaries with ArchUnit, because otherwise they erode."

---

## File index

| Path | What it is |
|---|---|
| [`related-concepts.md`](related-concepts.md) | Clean/onion, DDD tactical patterns, anemic vs rich, CQRS, modular monolith vs microservices |
| [`patterns.md`](patterns.md) | GoF and enterprise patterns in Spring codebases + anti-patterns |
| [`migration-and-hexagonal-lite.md`](migration-and-hexagonal-lite.md) | Middle ground and incremental migration plan |
| `snippets/layered/…` | Layered implementation, Mockito service test, layered ArchUnit test |
| `snippets/hexagonal/…` | Hexagonal implementation: domain, ports, application service, web/JPA/Kafka/outbox/REST adapters, composition root, Flyway SQL, all test levels |
| `snippets/patterns/…` | Pattern examples (Strategy, Factory, Template Method, Decorator, Observer, Builder, Specification) |
| `snippets/modulith/…` | Spring Modulith module declaration, cross-module event listener, `verify()` test |
| `snippets/build/maven/…`, `snippets/build/gradle/…` | Module-split build that enforces the dependency rule at compile time |
