# Copilot repository instructions - order-service

Order lifecycle service for a retail broker. Java 21, Spring Boot 3.x, PostgreSQL via Flyway, Kafka.
The full agent guide is `AGENTS.md` at the repository root; follow it. The essentials:

- Build and test with `./mvnw verify`; a single test with `./mvnw test -Dtest=ClassName`.
- Money is `Money(BigDecimal, Currency)`; never use `double` or `float` for amounts or prices.
- Kafka consumers must be idempotent (inbox table `processed_events`); never swallow exceptions in listeners.
- Use bound SQL parameters; sort columns only from an enum allow-list.
- Take `accountId` from the authenticated principal, never from the request.
- Never log personal data or request bodies.
- Do not modify existing Flyway migrations; add a new versioned file.
- Constructor injection only; no Spring imports in `..domain..`.

When reviewing pull requests, prioritise: order state transitions, money rounding and currency,
idempotency and concurrency, authorisation, error handling. Ignore formatting (Spotless enforces it).
