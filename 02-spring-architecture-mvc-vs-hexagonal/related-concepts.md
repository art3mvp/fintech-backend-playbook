# Related concepts and how they differ

Interviewers often ask these as "how is X different from hexagonal?". The short answer is usually: *different axis*. The table at the end lists which axis each concept addresses.

---

## 1. Onion and clean architecture

All three styles (hexagonal, onion and clean) share one rule: **source-code dependencies point towards the domain**. They differ in emphasis and vocabulary.

```mermaid
flowchart LR
    subgraph Onion["Onion"]
        direction TB
        o4["Infrastructure / UI / Tests"] --> o3["Application services"] --> o2["Domain services"] --> o1["Domain model"]
    end
    subgraph Clean["Clean"]
        direction TB
        c4["Frameworks & drivers<br/>(Spring, DB, Kafka)"] --> c3["Interface adapters<br/>(controllers, presenters, gateways)"] --> c2["Use cases<br/>(application business rules)"] --> c1["Entities<br/>(enterprise business rules)"]
    end
    subgraph Hex["Hexagonal"]
        direction TB
        h3["Adapters<br/>(driving + driven)"] --> h2["Ports<br/>(in + out)"] --> h1["Application core"]
    end
```

| | Hexagonal | Onion | Clean |
|---|---|---|---|
| Central metaphor | Ports on the sides of the application; adapters plug in | Concentric rings | Concentric rings with named layers |
| Emphasis | Symmetry: UI and DB are both "just adapters"; testability through ports | Layering *inside* the core (domain model vs domain services vs application services) | Use cases as first-class objects with input/output boundaries; "screaming architecture" |
| Typical Java package names | `adapter.in.web`, `application.port.out` | `domain.model`, `domain.service`, `application`, `infrastructure` | `entity`, `usecase`, `adapter`, `framework` |
| ArchUnit support | Model it with `onionArchitecture()` + adapters | `onionArchitecture()` | Model it with `layeredArchitecture()` or custom rules |

**How to answer in an interview:** "They are variations of the same idea. I use hexagonal vocabulary for the boundary (ports/adapters) and onion vocabulary for the inside (domain model vs domain services). What I enforce is the dependency rule, not the drawing."

One real difference: **clean architecture's presenters and output ports**. In strict clean architecture, the use case does not return a value; it calls an output boundary (presenter). In Spring REST services that is usually ceremony. Returning a result record (`PlaceOrderResult`) from the use case is the common, pragmatic choice.

---

## 2. DDD tactical patterns

DDD tactical patterns describe **what lives inside the core**. Hexagonal describes **how the core is isolated**. You can use DDD in a layered app (a rich JPA entity), and you can build a hexagon around an anemic model (pointless, but common).

| Pattern | Definition | In the snippets | Rules of thumb |
|---|---|---|---|
| **Entity** | Identity that persists through state changes | `Order` (identified by `OrderId`) | Equality by id, not by fields |
| **Value object** | Defined only by its values; immutable; self-validating | `Money`, `Quantity`, `Isin`, `OrderId`, `BuyingPower` | Java `record` + validation in the compact constructor. Replaces "primitive obsession" (`String isin`, `BigDecimal amount` without a currency) |
| **Aggregate / aggregate root** | Consistency boundary: a cluster of objects changed together in one transaction, accessed only through the root | `Order` is the root; status, quantity and limit price change only through its methods | One aggregate per transaction. Reference other aggregates **by id** (`AccountId`), not by object. Keep them small |
| **Domain event** | A fact that happened in the domain, named in the past tense | `OrderPlaced` (sealed `OrderEvent`) | Raised by the aggregate, collected (`pullEvents()`), published by the application after persisting |
| **Repository** | Collection-like access to aggregates; hides persistence | `OrderRepository` port (`save`, `findById`) | One repository per aggregate root, not per table. Returns aggregates, not DTOs or entities |
| **Domain service** | Domain logic that does not naturally belong to one entity | (none needed here; would go in `domain.service`) | Stateless. Example: FX-aware buying power across several currencies |
| **Factory** | Encapsulates complex creation and its invariants | `Order.newOrder(...)` vs `Order.rehydrate(...)` | Separate "create new" (enforces rules, raises events) from "reload from storage" (no rules, no events) |
| **Application service** | Orchestrates one use case; transaction boundary; no business rules | `PlaceOrderService` | If it contains an `if` about the business, move it to the domain |

**Aggregate design in a broker.** Is `Account` (with cash and positions) one aggregate with `Order` inside? No. That would serialise all order placement per account and make the aggregate huge. `Order` is its own aggregate in `order-service`. Cash and positions belong to `portfolio-service`, which owns buying power and the **reservation**. Consistency between them is **eventual**: it is driven by `OrderPlaced` and fill events. This is the usual answer to "what if two orders race for the same cash?": the reservation in portfolio-service is the single atomic decision point.

**Strategic DDD in one paragraph.** Bounded contexts (order, execution, portfolio, pricing, notification) each have their own model and language. "Position" in portfolio is not the same thing as an "order quantity". Context maps describe their relationships: portfolio is upstream of order for buying power, and order protects itself with an anti-corruption layer (`PortfolioBuyingPowerAdapter`). Bounded contexts are the best first guess for service or module boundaries.

---

## 3. Anemic vs rich domain model

```java
// ANEMIC (layered snippet): data bag + rules elsewhere
order.setStatus(OrderStatus.VALIDATED);        // any caller, any time, any status
if (bp.availableCash().compareTo(price.multiply(qty)) < 0) { ... }   // in OrderService

// RICH (hexagonal snippet): behaviour + invariants on the object
order.validate(buyingPower, referencePrice, now);   // throws InsufficientBuyingPowerException,
                                                    // enforces NEW -> VALIDATED, raises OrderPlaced
```

| | Anemic | Rich |
|---|---|---|
| Where rules live | Services (often duplicated across services) | On the entity / value objects |
| Invariant protection | None: public setters | Constructor/factory checks, no setters, legal transitions only |
| Testability | Rules tested through services, with mocks | Rules tested directly on the object |
| Works well with | CRUD, data pipelines, read models | Complex lifecycles (orders, payments, ledgers) |
| Spring/JPA friction | None | JPA wants a no-arg constructor, mutable fields and proxies; handle it with a separate entity or careful field access |

The "anemic domain model" is called an anti-pattern **when there are rules to protect**. For read models and simple CRUD, an anemic structure is simply data, and that is fine. Be precise about this in interviews.

---

## 4. CQRS (Command Query Responsibility Segregation)

**Idea:** use different models for writes (commands that go through aggregates and enforce rules) and reads (queries shaped for screens).

```mermaid
flowchart LR
    UI["Client"] -->|POST /orders| CMD["PlaceOrderUseCase<br/>(aggregate, rules)"]
    CMD --> W[("orders table")]
    CMD --> OBX[("outbox")]
    OBX -.-> K[["orders.v1"]]
    UI -->|GET /orders?status=open| Q["OrderQueryController"]
    Q --> RM[("orders table / view<br/>or a projection")]
    K -.optional.-> PROJ["Projection builder"] -.-> RM2[("read store<br/>e.g. DynamoDB / OpenSearch")]
```

**Levels, from cheap to expensive:**
1. **CQRS-lite (same database).** Commands go through the hexagon. Queries skip the domain and use a read-only repository, `JdbcClient` or Spring Data projections that return DTOs directly. No aggregate loading for list screens, no N+1, no mapping to domain. **This is the level most services should use.**
2. **Separate read tables or materialized views** in the same database, updated in the same transaction or by triggers.
3. **Separate read store** fed by events (Kafka → projection → DynamoDB/OpenSearch). This brings **eventual consistency** (a user may not see an order they just placed), plus replay, schema migrations of projections and more operations work.

```java
// CQRS-lite query side: no aggregate, no mapping to domain, straight to a DTO.
record OpenOrderView(UUID orderId, String isin, String side, BigDecimal quantity, String status, Instant createdAt) {}

List<OpenOrderView> openOrders(String accountId) {
    return jdbc.sql("""
            SELECT id AS order_id, isin, side, quantity, status, created_at
            FROM orders
            WHERE account_id = :accountId AND status IN ('NEW','VALIDATED','ROUTED','PARTIALLY_FILLED')
            ORDER BY created_at DESC
            LIMIT 200
            """)
        .param("accountId", accountId)
        .query(OpenOrderView.class)   // DataClassRowMapper: order_id -> orderId, created_at -> createdAt
        .list();
}
```

**When not to use full CQRS:** a single service with modest read load, when the team has no event-sourcing or projection experience, when users need strict read-your-writes, or when the domain is CRUD. **CQRS is not event sourcing.** Event sourcing (storing the events as the source of truth) is a separate, heavier decision. It is sometimes justified for ledgers and audit, but rarely for an order service in a first version.

---

## 5. Modular monolith vs microservices

These are **deployment and team-topology** decisions. Hexagonal is a **code-structure** decision inside one deployable unit.

```mermaid
flowchart TB
    subgraph MM["Modular monolith (one deployable)"]
        direction LR
        mo["order module<br/>(hexagonal inside)"] -- "OrderPlaced (in-process event,<br/>publication registry)" --> mp["portfolio module"]
        mo -- "API package call" --> mpr["pricing module"]
    end
    subgraph MS["Microservices"]
        direction LR
        so["order-service"] -- "orders.v1 (Kafka)" --> sp["portfolio-service"]
        so -- "REST" --> spr["pricing-service"]
    end
    MM -. "extract a module when it needs<br/>independent scaling/deploys" .-> MS
```

| | Modular monolith | Microservices |
|---|---|---|
| Deploy | One artifact, one pipeline | Independent per service |
| Cross-module calls | In-process method calls or events: fast, transactional if needed | Network: latency, partial failure, retries, idempotency, contract versioning |
| Data | One database, schema per module (enforced by convention or tools) | Database per service |
| Consistency | Can use local transactions across modules (careful: coupling) | Eventual consistency, sagas, outbox |
| Boundary enforcement | Spring Modulith `verify()`, ArchUnit, build modules | The network enforces it (and makes mistakes expensive) |
| Scaling | Whole app scales together | Per service (e.g. pricing gets 10× the instances) |
| Team fit | One or a few teams | Many teams needing autonomy |
| Ops cost | Low | High: service discovery, tracing, per-service CI/CD, on-call |

**Typical senior answer:** "Start with a modular monolith when the domain boundaries are still moving. Enforce module boundaries with Spring Modulith or ArchUnit, and integrate modules through events. Extract a module into a service when there is a concrete reason: independent scaling (pricing), a different release cadence, team autonomy, or a different tech or compliance need. If modules were already integrating by events with versioned contracts, extraction is mostly moving code and replacing in-process events with Kafka topics."

Acme Invest is described as microservices. In an interview, it is still worth saying that `order-service` itself could be a small modular monolith (order placement, amendments, order history), and that each module can be hexagonal inside.

---

## 6. Which axis does each concept address?

| Concept | Axis |
|---|---|
| Layered / hexagonal / onion / clean | Dependency direction **inside one deployable** |
| DDD tactical (aggregate, VO, event, repository) | **Modelling** of the domain core |
| DDD strategic (bounded context, context map) | **Boundaries** between models, teams and services |
| Anemic vs rich | **Where behaviour lives** |
| CQRS | **Separation of write and read models** |
| Event sourcing | **What is stored** as the source of truth |
| Modular monolith vs microservices | **Deployment and team** topology |
| Spring Modulith / ArchUnit / build modules | **Enforcement** of whichever boundaries you chose |
