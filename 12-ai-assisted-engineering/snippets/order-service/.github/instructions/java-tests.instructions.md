---
name: 'Java tests'
description: 'Use when creating or updating tests in order-service.'
applyTo: 'src/test/java/**/*.java'
---
- JUnit 5 + AssertJ. Use `@ParameterizedTest` with `@CsvSource` for tables of cases.
- Write tests from the specification or ticket, not by reading the implementation.
- Compare `BigDecimal`/`Money` with `isEqualByComparingTo`, never `isEqualTo`.
- Assert outcomes (returned value, persisted state, published event), not only `verify(mock)`.
- Anything touching the database or Kafka: integration test (`*IT.java`) with Testcontainers, no H2.
- Shared-state changes need a concurrency test (see `CashReservationConcurrencyIT`).
- Use synthetic data only: random UUIDs, fake ISINs like `XS0000000001`; never real customer data.
- Run `./mvnw test -Dtest=<ClassName>` after changing a test.
