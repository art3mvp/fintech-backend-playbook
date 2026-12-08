# Fintech Backend Playbook

A study and reference knowledge base for senior backend engineering in a retail investing
product: modern Java, Spring Boot, Kafka, AWS (serverless and managed), DynamoDB, Aurora,
system design, observability and AI-assisted engineering.

This is documentation with realistic snippets, not a runnable application. Every directory
uses the same example system so the pieces fit together.

## The running example: Acme Invest

A fictional retail broker made of five services.

```mermaid
flowchart LR
    client[Mobile / web app] --> order[order-service]
    order -- orders.v1 --> exec[execution-service]
    exec -- executions.v1 --> portfolio[portfolio-service]
    pricing[pricing-service] -- prices.v1 --> portfolio
    portfolio -- positions.v1 --> notif[notification-service]
    exec -- executions.v1 --> order
```

Order lifecycle: `NEW -> VALIDATED -> ROUTED -> PARTIALLY_FILLED -> FILLED | CANCELLED | REJECTED`.
Money is always `BigDecimal` plus an ISO 4217 currency.

## Contents

| # | Directory | What it covers |
|---|-----------|----------------|
| 01 | [Modern Java syntax](01-java-modern-syntax/) | Java 21 language features, collections, streams first, concurrency, `BigDecimal`, interview I/O |
| 02 | [Spring architecture: MVC vs hexagonal](02-spring-architecture-mvc-vs-hexagonal/) | The same use case built both ways, trade-offs, DDD, design patterns |
| 03 | [Kafka and event-driven design](03-kafka-event-driven/) | Internals, delivery guarantees, error handling, outbox, sagas, schema evolution, operations |
| 04 | [DynamoDB and NoSQL](04-dynamodb-nosql/) | Access-pattern-first modelling, single-table design, conditional writes, streams |
| 05 | [Aurora and SQL](05-aurora-sql/) | Aurora architecture, isolation and locking, indexing, JPA pitfalls, migrations |
| 06 | [AWS: serverless and managed](06-aws-serverless-and-managed/) | Lambda, ECS Fargate, integration services, IAM, two reference architectures |
| 07 | [System design](07-system-design/) | A repeatable framework and four worked designs you can explain out loud |
| 08 | [Monitoring and observability](08-monitoring-observability/) | Metrics, logs, traces, SLOs, alerting, incident response |
| 09 | [REST API design](09-rest-api-design/) | HTTP semantics, idempotency keys, pagination, errors, versioning, security |
| 10 | [Multi-currency and localization](10-multicurrency-and-localization/) | Money, FX, time zones, i18n, per-country rules |
| 11 | [Spring Boot](11-spring-boot/) | Container, auto-configuration, transactions, security, testing, production readiness |
| 12 | [AI-assisted engineering](12-ai-assisted-engineering/) | Agents, harnesses, instructions, prompts, skills, hooks, verification, responsible use |
| 13 | [Testing strategy](13-testing-strategy/) | Unit, integration, contract, property-based, concurrency, CI |
| 14 | [Resilience and security](14-resilience-and-security/) | Timeouts, retries, circuit breakers, threat modelling, OWASP, encryption |
| 15 | [Git flow and delivery](15-git-flow-and-delivery/) | Git in depth, branching models, CI/CD, deployment strategies |
| 16 | [Coding interview drills](16-coding-interview-drills/) | Patterns and original fintech-flavoured problems with tested Java solutions |
| 17 | [Product mindset and collaboration](17-product-mindset-and-collaboration/) | Working with Product and Operations, behavioural preparation, templates |

## How each directory is organised

- `README.md` opens with "What you must be able to say", then concepts with trade-offs,
  common mistakes, interview questions with model answers and a 60-second explanation.
- `snippets/` (or equivalent) holds a real-case implementation in the Acme Invest domain.

## Suggested order

1. **Coding round first:** 01, then 16. Write by hand, no AI help, timed.
2. **Core of the role:** 11, 02, 03, 09.
3. **Data and cloud:** 05, 04, 06.
4. **Design rounds:** 07, with 14, 08 and 10 as supporting material.
5. **How you work:** 12, 13, 15, 17.

## What has been run and what has not

- **Run and checked:** every solution in `16-coding-interview-drills` (`verify.sh`), every snippet in
  `01-java-modern-syntax` (`snippets/verify.sh`), the SQL in `05-aurora-sql` (against PostgreSQL 16),
  the Git scripts in `15-git-flow-and-delivery`, and the plain-Java domain classes across the repo.
- **Written against the documented APIs but not built:** snippets that depend on Spring, Kafka,
  the AWS SDK, JPA or test libraries. Treat them as reference implementations and build them in a
  real project before relying on a detail. Dependency versions in the `pom.xml` / Gradle files are
  starting points to check.

## Deliberate differences between directories

Some directories solve the same problem in different ways on purpose, so both can be compared:

- `03-kafka-event-driven` shows the order saga **orchestrated** (command and reply topics), while
  `07-system-design/designs/01-order-placement.md` shows it **choreographed** (portfolio-service
  publishes reservation results on `positions.v1`).
- `02-spring-architecture-mvc-vs-hexagonal` implements one use case both layered and hexagonal.
- Idempotency appears as an API filter (`09`), a Spring Boot starter with AOP (`11`), a database
  constraint (`05`, `14`) and a DynamoDB conditional write (`04`).

## Conventions

Java 21, Spring Boot 3.x, constructor injection, base package `com.acme.invest`.
Version-specific details (cloud limits, framework defaults, AI tooling) change often: check the
current official documentation before relying on a number.
