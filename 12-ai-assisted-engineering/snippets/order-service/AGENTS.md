# order-service

Places, cancels and tracks client orders for Acme Invest. Owns the order lifecycle
NEW -> VALIDATED -> ROUTED -> PARTIALLY_FILLED -> FILLED | CANCELLED | REJECTED.
Java 21, Spring Boot 3.x, PostgreSQL (Aurora) via Flyway, Kafka.

## Commands
- Build + all tests: `./mvnw verify`  (needs Docker for Testcontainers)
- Fast unit tests only: `./mvnw test`
- One test: `./mvnw test -Dtest=OrderStateMachineTest`
- Format (also run by a hook): `./mvnw spotless:apply`
- Mutation tests on a package: `./mvnw org.pitest:pitest-maven:mutationCoverage -DtargetClasses=com.acme.invest.order.fees.*`
- Run locally: `docker compose up -d postgres kafka && ./mvnw spring-boot:run -Dspring-boot.run.profiles=local`

## Map
- `com.acme.invest.order.api` - REST controllers, request/response DTOs, problem+json errors
- `com.acme.invest.order.domain` - `Order`, `OrderStatus`, `OrderStateMachine` (pure, no Spring)
- `com.acme.invest.order.application` - use cases (`PlaceOrder`, `CancelOrder`), transactions live here
- `com.acme.invest.order.persistence` - JDBC repositories, Flyway in `src/main/resources/db/migration`
- `com.acme.invest.order.messaging` - outbox publisher to `orders.v1`, consumer of `executions.v1`
- Docs index: `docs/README.md`. Decisions: `docs/adr/`. Runbooks: `docs/runbooks/`.

## Rules (non-negotiable)
- Money is `Money(BigDecimal amount, Currency currency)`. Never `double`/`float` for amounts, prices or FX rates.
- Every Kafka consumer is idempotent (inbox table `processed_events`), see `docs/adr/0007-idempotent-execution-consumer.md`.
- Events are published only through the outbox (`OrderEventPublisher`), never with `KafkaTemplate` inside a DB transaction.
- Shared state (balances, order status) is changed with atomic SQL or optimistic locking (`version` column), never read-modify-write in Java.
- SQL uses bound parameters. Dynamic identifiers (sort columns) come from an enum allow-list.
- `accountId` always comes from the authenticated principal, never from the request body.
- Do not catch and swallow exceptions in listeners; the container error handler retries and dead-letters.
- Never log request/response bodies or personal data; log internal UUIDs only.
- Never edit a Flyway migration that exists on `main`; add a new one (skill: `write-flyway-migration`).
- No new dependencies without asking; they must exist in the internal registry.
- Constructor injection only. Domain package has no Spring imports.

## Definition of done
- `./mvnw verify` green; new behaviour covered by tests that fail without the change.
- Tests assert outcomes (state, events, responses), not only mock interactions.
- API change -> `docs/api/openapi.yaml` updated. Event change -> Avro schema + `docs/api/asyncapi.yaml` updated, backward compatible.
- Behaviour/ops change -> runbook or ADR updated in the same PR.
- PR description uses the template, including the AI-assistance section.

## When unsure
Stop and ask instead of guessing, especially about order states, money rounding, or anything touching `executions.v1`.
