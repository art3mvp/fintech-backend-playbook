# Spring Boot versions: what changed and why (2.x -> 3.x -> 4.x)

Interviewers use "what changed in Boot 3?" to check whether you have really run an upgrade. This page lists the changes worth naming and the **reason** behind each. Facts were checked against the official release notes and migration guides (December 2026). Anything not confirmed is marked "check the current docs".

## Support status (check spring.io/projects/spring-boot#support before quoting)

| Line | Released | OSS support | Notes |
|---|---|---|---|
| 2.7 | 2022 | Ended | Last 2.x; introduced `AutoConfiguration.imports` |
| 3.0 | Nov 2022 | Ended | Java 17, Jakarta EE 9/10 |
| 3.5 | May 2025 | **Ended 2026-06-30** (3.5.16 published in June 2026) | Last 3.x; commercial support only after that |
| 4.0 | Nov 2025 | Ends 2026-12-31 (per a vendor EOL page; verify on spring.io) | Spring Framework 7, Jakarta EE 11 |
| 4.1 | June 2026 | Current (4.1.2 out in Oct 2026) | |

Practical message: a team on 3.5 today is already outside OSS support. A team on 2.7 is two majors behind.

---

## Boot 2.x -> 3.0 (the big one)

| Change | Why it matters / why it was done |
|---|---|
| **Java 17 baseline** | Records, sealed types and modern GC available everywhere; the framework can use them internally |
| **Jakarta EE 9/10: `javax.*` -> `jakarta.*`** | Java EE moved to the Eclipse Foundation, which could not use the `javax` namespace. Every Servlet, JPA, Validation and Mail import changes, and **every library must have a Jakarta version** (the real upgrade blocker). Tooling: OpenRewrite recipes |
| **Spring Framework 6** | Baseline for everything below |
| **Auto-config registration: `spring.factories` -> `META-INF/spring/...AutoConfiguration.imports`** (introduced in 2.7, `spring.factories` support for auto-config removed in 3.0) | One class per line, cheaper to read, a clear separation from other `spring.factories` uses. Old third-party starters silently stop auto-configuring |
| **AOT engine + GraalVM native image support GA** | Build-time processing of bean definitions for native images and faster startup |
| **Observability: Micrometer Observation + Micrometer Tracing** replaces Spring Cloud Sleuth | One instrumentation API gives metrics and traces; OpenTelemetry or Brave bridges |
| **`ProblemDetail` / `ErrorResponse`** (RFC 7807, now 9457) | A standard error body instead of ad-hoc JSON |
| **HTTP interface clients** (`@HttpExchange`) | Declarative clients without Feign |
| **Spring Security 6**: no `WebSecurityConfigurerAdapter`, `authorizeHttpRequests`, `requestMatchers`, `@EnableMethodSecurity`, lambda DSL | `AuthorizationManager`-based model, component-based configuration |
| **Hibernate 6** | New type system, better SQL; some query behaviour and type-mapping changes need testing |
| **Trailing-slash matching disabled by default** (Framework 6) | `/orders/` no longer matches `/orders`, which closes a class of security-rule mismatches. Clients that relied on it break |
| `RestTemplate` uses Apache HttpClient 5 | HttpClient 4 is no longer supported |
| Property renames (e.g. `spring.redis.*` -> `spring.data.redis.*`) | Use `spring-boot-properties-migrator` to find them at startup |

**Already in 2.6/2.7 and often forgotten:** circular references prohibited by default (2.6); `AutoConfiguration.imports` and `@AutoConfiguration` (2.7).

## Boot 3.1 - 3.5 highlights

| Version | Highlights (verified unless marked) |
|---|---|
| **3.1** | `@ServiceConnection` and `ConnectionDetails` (Testcontainers wiring without `@DynamicPropertySource`); Docker Compose support (`spring-boot-docker-compose`); Testcontainers at development time; SSL bundles |
| **3.2** | **Virtual threads** (`spring.threads.virtual.enabled`: Tomcat/Jetty, `@Async` executor, scheduler, Kafka/Rabbit listeners, Redis cluster executor, Pulsar); **`RestClient`**; **`JdbcClient`**; initial CRaC support; `spring.main.keep-alive` |
| **3.3** | CDS support (documented training-run workflow); `java -Djarmode=tools` extraction (check the current docs for 3.3 specifics) |
| **3.4** | **Structured logging** (`logging.structured.format.console/file = ecs \| gelf \| logstash`); **graceful shutdown on by default**; `@MockBean`/`@SpyBean` **deprecated** for `@MockitoBean`/`@MockitoSpyBean` (Spring Framework 6.2); `RestClient`/`RestTemplate` client choice via `spring.http.client.factory` (`http-components`, `jetty`, `reactor`, `jdk`, `simple`); clients follow redirects by default |
| **3.5** | `spring.config.import=env:VAR` loads several properties from one env var; `@ServletRegistration`/`@FilterRegistration`; only `applicationTaskExecutor` (no `taskExecutor` alias); `heapdump` endpoint access defaults to `NONE`; `.enabled` properties must be `true`/`false`; profile-name validation; `@ConditionalOnBooleanProperty`; bean conditions consider generics; `spring.task.execution.mode=force`; `TaskDecorator` applied to the scheduler; SSL for service connections; default Buildpacks builder `paketobuildpacks/builder-noble-java-tiny`; Spring Security 6.5, Kafka client 3.9, Testcontainers 1.21 |

## Boot 3.5 -> 4.0 (Nov 2025)

From the official 4.0 release notes and migration guide:

| Change | What to do / why |
|---|---|
| **Spring Framework 7, Spring Security 7, Jakarta EE 11 (Servlet 6.1)** | Java 17 stays the minimum; Kotlin 2.2+; GraalVM 25+ for native |
| **Modularisation of Boot itself**: modules `spring-boot-<technology>`, starters `spring-boot-starter-<technology>`, test starters `spring-boot-starter-<technology>-test` | Smaller, more focused jars. **`spring-boot-starter-web` deprecated in favour of `spring-boot-starter-webmvc`**; `spring-boot-starter-aop` renamed **`spring-boot-starter-aspectj`**; Flyway/Liquibase now need their starters. `spring-boot-starter-classic` / `-test-classic` bring back everything as a stepping stone. Auto-configuration classes moved packages, so update `@AutoConfiguration(after=...)` references and imports such as `EndpointRequest` |
| **`@MockBean` / `@SpyBean` removed** | Use `@MockitoBean` / `@MockitoSpyBean` (not usable inside `@Configuration` classes) |
| **`@SpringBootTest` no longer provides MockMvc, `WebTestClient` or `TestRestTemplate`** automatically | Add `@AutoConfigureMockMvc`, `@AutoConfigureTestRestTemplate` or `@AutoConfigureRestTestClient`; new **`RestTestClient`** |
| **Jackson 3** (`tools.jackson` packages; annotations stay `com.fasterxml.jackson.annotation`) | `@JsonComponent` -> `@JacksonComponent`; `Jackson2ObjectMapperBuilderCustomizer` -> `JsonMapperBuilderCustomizer`; define a `JsonMapper` bean (an `ObjectMapper` bean no longer replaces the auto-configured one). `spring-boot-jackson2` is a deprecated bridge |
| **Undertow dropped** | Not Servlet 6.1-compatible yet; use Tomcat or Jetty |
| Classic uber-jar loader and embedded launch scripts removed | Run with `java -jar` or as an extracted layout |
| **HTTP Service Clients auto-configuration** | `@ImportHttpServices(group=..., types=...)` + `spring.http.serviceclient.<group>.base-url/connect-timeout/read-timeout` |
| **API versioning** | `spring.mvc.apiversion.*` / `spring.webflux.apiversion.*` (Framework 7 first-class API versioning) |
| **`spring-boot-starter-opentelemetry`** | OTLP export of metrics and traces with the OpenTelemetry SDK auto-configured |
| Virtual threads also used by auto-configured JDK `HttpClient`-based clients | When `spring.threads.virtual.enabled=true` |
| JSpecify nullability annotations | Can break null-checked builds and Kotlin callers |
| Liveness/readiness probes enabled by default; DevTools live reload off by default | |
| Property moves, e.g. `spring.data.mongodb.*` connection props -> `spring.mongodb.*`, `spring.jackson.read/write.*` -> `spring.jackson.json.*`, `spring.dao.exceptiontranslation.enabled` -> `spring.persistence.exceptiontranslation.enabled` | `spring-boot-properties-migrator` |
| `@WithMockUser` etc. need `spring-boot-starter-security-test` | Test-starter modularisation |
| Ecosystem: **Spring Cloud AWS 4.x** for Boot 4 (3.4.x is the last for Boot 3.5); Testcontainers 2 (`org.testcontainers.postgresql.PostgreSQLContainer`, `org.testcontainers.kafka.KafkaContainer`); Resilience4j publishes a `resilience4j-spring-boot4` module; ShedLock 7.x supports Boot 3.4-4.x | Upgrade the ecosystem together, checking each compatibility matrix |

**Spring Framework 7 core resilience** (verified in the reference docs): `@EnableResilientMethods` enables `@Retryable` (defaults: 3 retries after the first attempt, 1-second delay; `includes`/`excludes`, `delay`, `multiplier`, `jitter`, `maxDelay`; works with reactive return types) and `@ConcurrencyLimit` (a concurrency throttle per bean or method, intended in particular for virtual threads). `RetryTemplate`/`RetryPolicy` cover programmatic use. Circuit breakers still come from Resilience4j.

## Boot 4.1 (June 2026)

Highlights from the release announcement: Spring gRPC support; updated Jackson configuration properties and customisation; **SSRF mitigation for HTTP clients** via `InetAddressFilter`; observability and OpenTelemetry updates; Log4j file rotation. For details, read the 4.1 release notes.

## How to talk about it in an interview

> "Boot 3 was a platform reset: Java 17, Jakarta namespaces, Framework 6 with AOT and observation, ProblemDetail, HTTP interfaces and Security 6's new configuration model. The 3.x minors then added the things I use daily: service connections for Testcontainers, virtual threads, RestClient and JdbcClient, structured logging, graceful shutdown by default and `@MockitoBean`. Boot 4 modularised Boot itself, moved to Framework 7, Security 7 and Jackson 3, removed `@MockBean`, and added auto-configured HTTP service clients, API versioning and an OpenTelemetry starter. Upgrade path: latest 3.5, zero deprecation warnings, properties migrator, OpenRewrite, the `classic` starters as a bridge, then remove the bridge module by module."
