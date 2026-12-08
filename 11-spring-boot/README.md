# 11 - Spring Boot 3.x: internals and senior-level practice

## What you must be able to say

1. Spring Boot is a Spring application context plus opinionated, conditional auto-configuration. Every "magic" feature (`@Transactional`, `@Cacheable`, `@Async`, `@PreAuthorize`, Resilience4j) is a **proxy** created by a bean post-processor, which is why self-invocation silently disables it.
2. Auto-configuration is a list of `@AutoConfiguration` classes in `META-INF/spring/...AutoConfiguration.imports`, processed **after** my own configuration and guarded by `@ConditionalOn...`, so my beans always win. I debug it with the conditions report (`--debug` or `/actuator/conditions`).
3. A transaction is a thread-bound resource opened by a proxy: I keep it short, never wrap remote calls in it, and publish integration events only **after commit** (`@TransactionalEventListener`), or with an outbox if the event must not be lost.
4. With Java 21 virtual threads (`spring.threads.virtual.enabled=true`), the thread pool stops being the limit for blocking I/O; connection pools and downstream capacity become the limit, so plain Spring MVC covers most cases that used to need WebFlux.
5. Production-ready means: validated config, secrets from AWS rather than the repo, Actuator probes, metrics and traces, graceful shutdown, a layered container image sized to the cgroup, fast and focused tests (slices + Testcontainers), and one minor version at a time on upgrades.

> **Version note (December 2026).** This document targets **Spring Boot 3.5.x** (Spring Framework 6.2, Security 6.5, Java 21) because that is what most production services still run. Open-source support for 3.5 ended on 2026-06-30. The current line is **4.1** (4.0 came out in Nov 2025, 4.1 in June 2026). Every place where 4.x differs is flagged, and [version-changes.md](version-changes.md) has the full 2.x -> 3.x -> 4.x story. Interviewers like to ask "what changed and why", so read it.

---

## Table of contents

1. [Core container](#1-core-container)
2. [Auto-configuration and starters](#2-auto-configuration-and-starters)
3. [Configuration, profiles, secrets](#3-configuration-profiles-secrets)
4. [Web layer](#4-web-layer)
5. [Data and transactions](#5-data-and-transactions)
6. [Messaging (brief)](#6-messaging-brief)
7. [Security](#7-security)
8. [Async, scheduling, resilience, shutdown](#8-async-scheduling-resilience-shutdown)
9. [AOP with a real example](#9-aop-with-a-real-example)
10. [Testing](#10-testing)
11. [Production readiness](#11-production-readiness)
12. [Snippet index](#12-snippet-index)
13. [Common mistakes / red flags](#13-common-mistakes--red-flags)
14. [Interview questions](#14-interview-questions)
15. [Explain it in 60 seconds](#15-explain-it-in-60-seconds)

---

## 1. Core container

### 1.1 IoC in one paragraph

The `ApplicationContext` is a registry of **bean definitions** (recipes: class, scope, dependencies, init/destroy methods, qualifiers) and a factory that turns them into **bean instances**. Inversion of control means my classes declare what they need (constructor parameters) and the container decides how and when to supply it. What I get from this: I can replace implementations (tests, profiles, auto-config back-off), and the container can wrap beans in proxies to add cross-cutting behaviour without changing my code.

Two phases matter for almost every interview answer:

| Phase | What happens | Extension point |
|---|---|---|
| **Definition phase** | Component scan, `@Bean` methods, `@Import`, auto-configuration register `BeanDefinition`s. Nothing is instantiated yet. | `BeanFactoryPostProcessor` / `BeanDefinitionRegistryPostProcessor` (e.g. `ConfigurationClassPostProcessor` parses `@Configuration`, `PropertySourcesPlaceholderConfigurer` resolves `${...}`) |
| **Instance phase** | Singletons are created eagerly at refresh, dependencies are injected, callbacks run, proxies are applied. | `BeanPostProcessor` (e.g. `AutowiredAnnotationBeanPostProcessor`, `CommonAnnotationBeanPostProcessor` for `@PostConstruct`, `AbstractAutoProxyCreator` for AOP) |

A `BeanFactoryPostProcessor` changes **recipes**; a `BeanPostProcessor` changes **instances**. A BPP that depends on ordinary beans forces those beans to be created early, before all the other post-processors are registered. You then get the "Bean X is not eligible for getting processed by all BeanPostProcessors" log line, and X silently loses things like `@Transactional`. That is why BPP `@Bean` methods should be `static` and depend on nothing.

### 1.2 Bean lifecycle

```mermaid
flowchart TD
    A[Bean definitions registered<br/>scan, @Bean, @Import, auto-config] --> B[BeanFactoryPostProcessors<br/>modify definitions, resolve placeholders]
    B --> C[Instantiate<br/>constructor injection happens here]
    C --> D[Populate<br/>field/setter injection - avoid]
    D --> E[Aware callbacks<br/>BeanNameAware, ApplicationContextAware]
    E --> F[BPP.postProcessBeforeInitialization<br/>@PostConstruct runs here]
    F --> G[InitializingBean.afterPropertiesSet<br/>custom init-method]
    G --> H[BPP.postProcessAfterInitialization<br/>AOP PROXY is created here and replaces the bean]
    H --> I[SmartInitializingSingleton<br/>after ALL singletons exist]
    I --> J[SmartLifecycle.start by phase<br/>web server, Kafka listener containers, schedulers]
    J --> K[ContextRefreshedEvent -> ApplicationStartedEvent<br/>-> CommandLineRunner/ApplicationRunner -> ApplicationReadyEvent]
    K --> L((Running))
    L --> M[Shutdown: SmartLifecycle.stop by phase, in reverse<br/>graceful web drain, Kafka containers stop]
    M --> N[@PreDestroy -> DisposableBean.destroy -> destroy-method]
```

Things people get wrong:

- `@PostConstruct` runs **before** the proxy exists. Calling a `@Transactional` method of the same bean from `@PostConstruct` runs without a transaction. For "do X when the app is ready", use `ApplicationReadyEvent` or `SmartLifecycle`.
- Heavy work in constructors or `@PostConstruct` makes startup slow and makes the CDS/AOT training run (Section 11) fragile.
- `SmartLifecycle` phases control **start and stop order**. That is how Boot makes the web server stop taking requests before Kafka consumers stop, and stops both before the DataSource closes.

### 1.3 Scopes

| Scope | Lifetime | Notes |
|---|---|---|
| `singleton` (default) | One per context | Must be thread-safe: no mutable per-request state in fields. |
| `prototype` | New instance per lookup | The container does **not** call destroy callbacks. Injecting it into a singleton gives you **one** instance forever. Use `ObjectProvider<T>` to get a fresh one. |
| `request` / `session` / `application` | Per HTTP request / session / ServletContext | Injected into singletons through a **scoped proxy**, which looks up the current instance on each call. |
| custom | e.g. Spring Cloud's `refresh` scope | Rebuilt when configuration changes. |

### 1.4 Constructor injection, and why

- **Immutability and completeness:** `final` fields, and the object can never exist half-wired.
- **Explicit dependencies:** a constructor with 8 parameters is a visible design smell. With field injection it stays hidden.
- **Testable without Spring:** `new OrderService(mockPricing, ...)`.
- **Fails fast on cycles:** constructor cycles cannot be resolved, so they show up at startup (see 1.7).
- A single constructor needs no `@Autowired`.

Field injection (`@Autowired private Foo foo`) needs reflection, hides dependencies, cannot be `final`, and forces Spring (or reflection) into unit tests. The brief convention for this repo: constructor injection only.

### 1.5 `@Configuration` vs `@Component` (full vs lite mode)

`@Configuration` classes are, by default (`proxyBeanMethods = true`), subclassed with **CGLIB**, so calling one `@Bean` method from another returns the **container's singleton** instead of a new object. `@Bean` methods in a `@Component` (or in `@Configuration(proxyBeanMethods = false)`) are "lite": a direct call is just a Java call and creates a **second instance** that is not managed.

```java
@Configuration // full mode: kafkaTemplate() returns the singleton
class Cfg {
    @Bean ProducerFactory<String, String> pf() { ... }
    @Bean KafkaTemplate<String, String> kafkaTemplate() { return new KafkaTemplate<>(pf()); }
}
```

Boot's own auto-configurations use `proxyBeanMethods = false` (the `@AutoConfiguration` default) and express dependencies as **method parameters**, which avoids the CGLIB subclass, starts faster and works in native images. Do the same: `@Configuration(proxyBeanMethods = false)` and inject through parameters (see [HttpClientsConfig.java](snippets/order-service/src/main/java/com/acme/invest/order/config/HttpClientsConfig.java)).

### 1.6 Proxies: JDK vs CGLIB, and the self-invocation trap

Spring AOP works at **runtime with proxies**: the bean other beans receive is a wrapper that runs interceptors (transaction, cache, async, security, retry) and then calls the target.

| | JDK dynamic proxy | CGLIB proxy |
|---|---|---|
| Mechanism | Implements the bean's **interfaces** | Generates a **subclass** of the bean class |
| Inject by concrete class? | No (only the interface type) | Yes |
| Limits | Only interface methods are advised | Cannot advise `final` classes/methods or `private` methods; Kotlin classes are final by default (`kotlin-spring` plugin opens them) |
| Spring Boot default | Only when `spring.aop.proxy-target-class=false` | **Default** (`proxy-target-class=true`, so CGLIB even when interfaces exist) |

Since Spring 4, CGLIB proxies are created with Objenesis, so your constructor is **not** called twice.

**Self-invocation:** inside the target, `this` is the raw object, not the proxy. `this.persist()` never passes through `TransactionInterceptor`, so `@Transactional`, `@Cacheable`, `@Async`, `@Retryable`, `@PreAuthorize` and `@Idempotent` on the called method are **ignored, silently**.

```mermaid
sequenceDiagram
    participant C as OrderController
    participant P as OrderService PROXY (CGLIB)
    participant T as OrderService target
    C->>P: place(cmd)
    P->>P: interceptors run (tx, security, retry...)
    P->>T: place(cmd)
    T->>T: this.persist(cmd)  -- proxy bypassed, no TX
    Note over T: @Transactional on persist() is ignored
```

[snippets/proxy-demo/ProxyDemo.java](snippets/proxy-demo/ProxyDemo.java) reproduces it with a plain JDK proxy (run `java ProxyDemo.java`):

```
Self-invocation:     [pricing call for IE00B4L5Y983, INSERT order IE00B4L5Y983]
Through the proxy:   [pricing call for IE00B4L5Y983, BEGIN, INSERT order IE00B4L5Y983, COMMIT]
```

The Acme Invest version of the bug is in [SelfInvokingOrderService.java](snippets/order-service/src/main/java/com/acme/invest/order/antipattern/SelfInvokingOrderService.java), and the integration test proves the consequence: the order row is saved (the repository has its own transaction), but the `AFTER_COMMIT` Kafka publisher never fires because no transaction was active. **Fixes, best first:** move the method to another bean ([OrderService](snippets/order-service/src/main/java/com/acme/invest/order/app/OrderService.java) -> [OrderWriter](snippets/order-service/src/main/java/com/acme/invest/order/app/OrderWriter.java)), use `TransactionTemplate`, inject your own proxy (`@Lazy` self-reference or `ObjectProvider`), or use AspectJ weaving.

```java
// Programmatic alternative inside the same class: explicit and proxy-independent
return transactionTemplate.execute(status -> {
    var order = orders.save(Order.newOrder(...));
    events.publishEvent(OrderPlacedEvent.from(order, now));
    return order;
});
```

### 1.7 Circular dependencies

Spring Boot has **prohibited circular references by default since 2.6** (`spring.main.allow-circular-references=false`). With constructor injection a cycle can never be resolved and fails with `BeanCurrentlyInCreationException`. With field/setter injection Spring *could* resolve it through an "early reference" from its third-level singleton cache, which is why the default was changed: it hid bad designs and could hand out the raw bean instead of the proxy.

How to fix one (in this order): find the missing third concept and extract it; invert one direction with an application event; or, as a last resort, put `@Lazy` on one injection point (this injects a lazy-resolution proxy).

### 1.8 Conditional beans

`@Conditional(SomeCondition.class)` is the primitive. Everything else builds on it:

| Annotation | Typical use |
|---|---|
| `@Profile("local")` | Environment-specific behaviour (it is a condition too) |
| `@ConditionalOnProperty(name="acme.scheduling.enabled", havingValue="true", matchIfMissing=true)` | Feature switches ([SchedulingConfig](snippets/order-service/src/main/java/com/acme/invest/order/config/SchedulingConfig.java)). Boot 3.5 adds `@ConditionalOnBooleanProperty`. |
| `@ConditionalOnClass` / `@ConditionalOnMissingClass` | Activate only if a library is on the classpath |
| `@ConditionalOnBean` / `@ConditionalOnMissingBean` | "Provide a default unless the app defined one" (back-off) |
| `@ConditionalOnWebApplication(type = SERVLET)` | Servlet vs reactive vs non-web |
| `@ConditionalOnThreading(Threading.VIRTUAL)` | Boot 3.2+: different beans when virtual threads are on |
| `@ConditionalOnCloudPlatform(KUBERNETES)` | Platform-specific beans |
| `@ConditionalOnSingleCandidate`, `@ConditionalOnResource`, `@ConditionalOnExpression` | Less common |

**Rule:** `@ConditionalOnBean` only sees bean definitions registered **so far**. It is reliable in auto-configurations (which are ordered and run after user configuration) and unreliable in normal `@Configuration` classes, whose processing order is not guaranteed.

---

## 2. Auto-configuration and starters

### 2.1 How it works

```mermaid
flowchart LR
    A["@SpringBootApplication<br/>= @SpringBootConfiguration<br/>+ @ComponentScan<br/>+ @EnableAutoConfiguration"] --> B[AutoConfigurationImportSelector<br/>a DeferredImportSelector]
    B --> C["Read META-INF/spring/<br/>org.springframework.boot.autoconfigure.AutoConfiguration.imports<br/>from EVERY jar"]
    C --> D[Fast filter: OnClass / OnBean / OnWebApplication<br/>using precomputed spring-autoconfigure-metadata]
    D --> E[Remove exclusions<br/>exclude=..., spring.autoconfigure.exclude]
    E --> F[Sort: @AutoConfiguration before/after,<br/>@AutoConfigureOrder]
    F --> G[Evaluate remaining conditions per class and @Bean method]
    G --> H[Register bean definitions]
```

Key points:

- **Deferred:** auto-configurations are imported **after** all user configuration has been parsed, so `@ConditionalOnMissingBean` sees my beans and backs off. That is the whole "convention, but override anything" contract.
- **Registration file:** since Boot 2.7, auto-configs are listed in `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`. Boot 3.0 removed support for registering them through `spring.factories` (which is still used for other things, such as `EnvironmentPostProcessor` and failure analyzers).
- **Not component-scanned:** an auto-configuration must never sit in a package the app scans, or it would be loaded as normal configuration, unordered and without the deferral.
- **Starters** are just dependency bundles (often an empty jar plus a POM). `spring-boot-starter-web` brings Spring MVC, Jackson, Tomcat and the auto-configure jar. The behaviour comes from the auto-configurations that the classpath activates.

### 2.2 Writing your own starter

Use case at Acme Invest: every API that creates resources (orders, transfers, watchlists) needs the same `Idempotency-Key` handling. Copy-pasting it means it drifts between services, so it is packaged once as [acme-idempotency-spring-boot-starter](snippets/acme-idempotency-spring-boot-starter/):

- [IdempotencyAutoConfiguration.java](snippets/acme-idempotency-spring-boot-starter/src/main/java/com/acme/invest/idempotency/IdempotencyAutoConfiguration.java): `@AutoConfiguration(after = {JdbcClientAutoConfiguration.class, JacksonAutoConfiguration.class})`, `@ConditionalOnClass`, `@ConditionalOnWebApplication`, `@ConditionalOnProperty(... matchIfMissing = true)`, and `@ConditionalOnMissingBean` on every bean.
- [AutoConfiguration.imports](snippets/acme-idempotency-spring-boot-starter/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports): one line, the class name.
- [IdempotencyProperties.java](snippets/acme-idempotency-spring-boot-starter/src/main/java/com/acme/invest/idempotency/IdempotencyProperties.java): `@ConfigurationProperties` record plus `spring-boot-configuration-processor`, so users get IDE autocompletion.
- The SPI interface (`IdempotencyStore`) with a default JDBC implementation that a service can replace by declaring its own bean (Redis, DynamoDB).
- [pom.xml](snippets/acme-idempotency-spring-boot-starter/pom.xml): imports the Boot BOM rather than inheriting the parent, marks integration dependencies `optional`, and adds `spring-boot-autoconfigure-processor` (it precomputes conditions so Boot can skip classes without loading them).

Naming: `acme-idempotency-spring-boot-starter`. The `spring-boot-starter-*` prefix is reserved for the Spring Boot team. The textbook layout splits it into `-autoconfigure` (code) and `-starter` (dependencies only). Test an auto-configuration with `ApplicationContextRunner`, which is fast, needs no full app and makes it easy to assert conditions:

```java
new ApplicationContextRunner()
    .withConfiguration(AutoConfigurations.of(IdempotencyAutoConfiguration.class))
    .withPropertyValues("acme.idempotency.enabled=false")
    .run(ctx -> assertThat(ctx).doesNotHaveBean(IdempotencyAspect.class));
```

(For a servlet-only auto-config, use `WebApplicationContextRunner`.)

### 2.3 Debugging auto-configuration

- `--debug` or `debug=true` prints the **CONDITIONS EVALUATION REPORT**: positive matches (what was configured and why), negative matches (what was skipped, and the exact condition that failed), exclusions and unconditional classes. This is the first thing to read when "my bean is not there" or "Boot configured something I did not ask for".
- `/actuator/conditions` shows the same report at runtime. `/actuator/beans` lists beans and their dependencies. `/actuator/configprops` and `/actuator/env` show bound properties and which property source won (values are masked by default).
- `/actuator/startup` (with `BufferingApplicationStartup`) shows startup steps and their durations, useful for startup time work.
- To exclude an auto-configuration: `@SpringBootApplication(exclude = X.class)` or `spring.autoconfigure.exclude=...`. A better fix is usually to define your own bean, so the default backs off.

---

## 3. Configuration, profiles, secrets

### 3.1 Property source precedence (later wins)

From lowest to highest (simplified; the full list is in the Boot reference "Externalized Configuration"):

1. Default properties (`SpringApplication.setDefaultProperties`)
2. `@PropertySource` on `@Configuration` classes
3. Config data: `application.yml` in the jar, then profile-specific in the jar, then `application.yml` outside the jar, then profile-specific outside the jar
4. `random.*` values
5. **OS environment variables**
6. Java system properties (`-D`)
7. `SPRING_APPLICATION_JSON`
8. **Command-line arguments**
9. Test-only: `@TestPropertySource`, `@DynamicPropertySource`, `@SpringBootTest(properties=...)`

Imported config data (`spring.config.import=aws-secretsmanager:...`, `configtree:`, `env:`) is treated like a config file and **overrides the file that imports it**.

Relaxed binding maps `acme.orders.quote-max-age` to the env var `ACME_ORDERS_QUOTEMAXAGE` (dots become underscores, dashes are removed, uppercase). Lists in env vars use an index: `ACME_ORDERS_SUPPORTEDCURRENCIES_0_=EUR`.

### 3.2 Profiles: use them for behaviour, not for every environment

[application.yml](snippets/order-service/src/main/resources/application.yml) has defaults, then `---` documents with `spring.config.activate.on-profile: local | prod | test`. Guidelines:

- A profile changes **behaviour**: local tooling (Docker Compose, debug logs), JSON logs in prod, scheduling off in tests.
- Environment-specific **values** (URLs, pool sizes, limits) come from the environment: env vars, Parameter Store or Kubernetes ConfigMaps. Otherwise you end up with `application-dev/test/uat/preprod/prod.yml` drift, and with a build artifact that knows about every environment. Twelve-factor says the same artifact is promoted unchanged.
- Profile groups (`spring.profiles.group.prod=aws,json-logs`) combine small profiles.
- `spring.profiles.active` cannot be set inside a profile-specific document. Boot 3.5 also validates profile names (letters, digits, `-`, `_`; 3.5.1 also allows `.`, `+` and `@`).

### 3.3 `@ConfigurationProperties` with records and validation

[OrderServiceProperties.java](snippets/order-service/src/main/java/com/acme/invest/order/config/OrderServiceProperties.java):

```java
@Validated
@ConfigurationProperties(prefix = "acme.orders")
public record OrderServiceProperties(
        @NotEmpty Set<Currency> supportedCurrencies,
        @DefaultValue("true") boolean marketOrdersEnabled,
        @NotNull Duration quoteMaxAge,
        ...
        @Valid @NotNull Limits limits,
        @Valid @NotNull Pricing pricing) { ... }
```

Why this rather than `@Value`: type-safe (`Duration`, `URI`, `Currency`, `BigDecimal`), grouped, immutable (records use constructor binding), **validated at startup** (a bad deploy fails the readiness gate instead of failing the first order at 3am), documented through generated metadata, and easy to build in a unit test. `@Value` is fine for a single isolated value such as the CORS list in `SecurityConfig`. Register records with `@ConfigurationPropertiesScan` or `@EnableConfigurationProperties`.

### 3.4 Secrets: AWS Secrets Manager and Parameter Store via Spring Cloud AWS

Spring Cloud AWS 3.x plugs into Boot's ConfigData API, so secrets are just another `spring.config.import`:

```yaml
spring:
  config:
    activate:
      on-profile: prod
    import:
      - aws-secretsmanager:/acme/prod/order-service/db?prefix=spring.datasource.   # JSON keys -> spring.datasource.username/password
      - aws-parameterstore:/acme/order-service/prod/                                # each parameter under the path -> a property
```

Facts checked against the awspring reference docs:

- Starters: `io.awspring.cloud:spring-cloud-aws-starter-secrets-manager` and `...-starter-parameter-store`. Versions come from the `spring-cloud-aws-dependencies` BOM. Compatibility: **3.4.x for Boot 3.5**, **4.x for Boot 4** (check the project README table).
- A JSON secret becomes one property per top-level key. `?prefix=` puts a prefix in front of each key. Several imports can go on one line, separated by `;`. `optional:` lets startup continue when the secret is missing. **Do not** use `optional:` in prod for things you need: failing fast is the point.
- IAM: `secretsmanager:GetSecretValue`; `ssm:GetParametersByPath` (plus `kms:Decrypt` for SecureString). Credentials come from the default AWS chain (EKS Pod Identity/IRSA, ECS task role). They never go in properties.
- Reload: `spring.cloud.aws.secretsmanager.reload.strategy` (`refresh` or `restart_context`). Secrets are read at startup by default. For **DB password rotation**, prefer a driver/wrapper that re-reads the secret on authentication failure (for example the AWS Advanced JDBC Wrapper) or IAM database authentication, over refreshing the whole context.
- Alternatives: on Kubernetes, the External Secrets Operator or the Secrets Store CSI driver mount secrets as files, and Boot reads them with `spring.config.import=configtree:/mnt/secrets/`. This keeps AWS-specific code out of the app. Either way, the rule is: **no secret in git, in the image or in plain env vars that show up in `/actuator/env` dumps** (Boot masks values by default; keep it that way).

---

## 4. Web layer

### 4.1 DispatcherServlet request flow

```mermaid
flowchart TD
    R[HTTP request] --> T[Tomcat connector thread<br/>virtual thread if enabled]
    T --> F1[Servlet filters in order:<br/>observation/tracing, CharacterEncoding,<br/>DelegatingFilterProxy -> FilterChainProxy -> SecurityFilterChain,<br/>your OncePerRequestFilters]
    F1 --> DS[DispatcherServlet.doDispatch]
    DS --> HM[HandlerMapping<br/>RequestMappingHandlerMapping finds @RequestMapping method<br/>returns HandlerExecutionChain = handler + interceptors]
    HM --> I1[HandlerInterceptor.preHandle]
    I1 --> HA[HandlerAdapter<br/>RequestMappingHandlerAdapter]
    HA --> AR[Argument resolvers<br/>@PathVariable, @RequestParam,<br/>@RequestBody via HttpMessageConverter - Jackson<br/>@Valid -> Bean Validation]
    AR --> CP[Controller PROXY<br/>method security, @Idempotent aspect]
    CP --> CT[Controller method]
    CT --> RV[Return value handler<br/>@ResponseBody -> content negotiation -> HttpMessageConverter writes body]
    RV --> I2[postHandle - body already written for REST]
    I2 --> I3[afterCompletion - always, even on error]
    CT -. exception .-> ER[HandlerExceptionResolvers<br/>1 ExceptionHandlerExceptionResolver: @ExceptionHandler / @ControllerAdvice<br/>2 ResponseStatusExceptionResolver<br/>3 DefaultHandlerExceptionResolver]
    ER -. unresolved .-> EP[Container error dispatch -> /error<br/>BasicErrorController]
```

### 4.2 Filters vs interceptors vs AOP

| | Servlet `Filter` | `HandlerInterceptor` | AOP aspect |
|---|---|---|---|
| Layer | Servlet container, before Spring MVC | Inside DispatcherServlet, around the handler | Around any Spring bean method |
| Knows the handler method? | No | Yes (`HandlerMethod`) | Yes, plus typed arguments and return value |
| Sees raw request/response streams? | Yes, and can wrap them | Mostly no (body already consumed) | No |
| Runs for non-MVC requests (static, actuator on another port, errors)? | Yes | Only MVC-dispatched requests | Only proxied bean calls |
| Good for | Security, tracing, CORS, request logging, compression, rate limiting at the edge | Locale, per-handler checks based on annotations, timing per handler | Business-level cross-cutting concerns on typed data: idempotency, audit, metrics per use case |

Spring Security is a filter because it must run before anything else and also protect non-MVC endpoints. `@Idempotent` is an aspect because it needs the typed return value to store and replay.

### 4.3 Validation

- `@Valid @RequestBody OrderRequest` validates with Jakarta Bean Validation (Hibernate Validator). A failure throws `MethodArgumentNotValidException`, which becomes a 400.
- Cross-field rules: an `@AssertTrue` method, or a class-level custom constraint ([OrderRequest.java](snippets/order-service/src/main/java/com/acme/invest/order/web/OrderRequest.java): a LIMIT order requires `limitPrice`).
- `@Validated` on a bean enables **method validation** (constraints on `@PathVariable`/`@RequestParam` or service parameters). Since Spring 6.1, MVC also applies method validation to controller parameters automatically when they carry constraints, and reports failures as `HandlerMethodValidationException`.
- Bean Validation checks **shape**: format, ranges, required fields. Business rules that need state or IO (enough cash? market open? notional limit?) belong in the domain or service and produce a 422, not a 400.

### 4.4 Errors with ProblemDetail (RFC 9457)

Spring Framework 6 added `ProblemDetail`, `ErrorResponse` and `ErrorResponseException`. [ApiExceptionHandler.java](snippets/order-service/src/main/java/com/acme/invest/order/web/ApiExceptionHandler.java) extends `ResponseEntityExceptionHandler`, so **every** Spring MVC exception (400, 405, 415, ...) renders as `application/problem+json`, and adds domain mappings:

| Exception | Status | Why |
|---|---|---|
| Bean Validation failure | 400 + `errors[]` | Malformed request |
| `OrderRejectedException` | 422 + `reasonCode` | Well-formed but breaks a business rule; clients switch on the stable code |
| `OrderNotFoundException` | 404 | Also returned for **other users'** orders, so the API does not reveal that an ID exists |
| `ObjectOptimisticLockingFailureException`, `IdempotencyConflictException` | 409 | Concurrent modification or key reuse |
| `PricingUnavailableException` | 503 + `Retry-After` | Dependency down; fail closed |

Without extending the base class, `spring.mvc.problemdetails.enabled=true` turns on ProblemDetail rendering for the built-in exceptions. Never add `@ExceptionHandler(Exception.class)` without care: it catches `AccessDeniedException` from `@PreAuthorize` and turns a 403 into a 500.

### 4.5 MVC vs WebFlux, and what virtual threads change

Before Java 21 the argument went: thread-per-request MVC wastes a ~1 MB platform thread on every blocked I/O call, so at high concurrency and with slow downstreams you either grow huge pools or go reactive (WebFlux plus Reactor plus R2DBC/WebClient everywhere).

With `spring.threads.virtual.enabled=true` (Boot 3.2+, Java 21+), Boot runs **Tomcat/Jetty request handling, the `@Async` executor (`SimpleAsyncTaskExecutor`), the `taskScheduler` (`SimpleAsyncTaskScheduler`), Kafka and RabbitMQ listener containers** and a few more on virtual threads. A blocking call parks the virtual thread and frees the carrier thread, so blocking code scales to many concurrent I/O-bound requests **with ordinary imperative code**, ordinary stack traces, ordinary `ThreadLocal`-based tracing and security, and JDBC/JPA.

What virtual threads do **not** fix:

- **Downstream capacity.** 10,000 concurrent requests still share a Hikari pool of 20 connections. The pool (with its `connection-timeout`) is now your real concurrency limit and backpressure. Add explicit limits for other downstreams too: a Resilience4j bulkhead, a semaphore, or Spring 7's `@ConcurrencyLimit`.
- **CPU-bound work.** No gain.
- **Pinning.** On JDK 21-23, blocking inside `synchronized` pins the carrier thread. JDK 24 (JEP 491) removed that for `synchronized`, but native frames still pin. Watch with JFR (`jdk.VirtualThreadPinned`).
- **Unbounded `@Async`.** With virtual threads the executor is no longer a bounded pool with a queue, so pool properties are ignored. A burst of async tasks can flood a dependency.
- **Huge ThreadLocal state** multiplied by a million threads costs memory. Scoped values are the long-term answer.

When WebFlux still wins: streaming (SSE, WebSocket fan-out, large downloads), real **backpressure** across a pipeline, API gateways (Spring Cloud Gateway), and teams already fluent in Reactor. For a CRUD/transactional service such as order-service, **MVC plus virtual threads** is the pragmatic default in 2026. Never call blocking code on a WebFlux event-loop thread.

### 4.6 RestClient and HTTP interface clients

- `RestTemplate`: still supported, in maintenance mode. `WebClient`: reactive and needs the reactive stack. **`RestClient`** (Spring 6.1 / Boot 3.2): synchronous, fluent, built on the same `HttpMessageConverter`s. It is the default choice for MVC services, especially with virtual threads.
- **HTTP interface clients:** declare an interface with `@HttpExchange`/`@GetExchange` ([PricingClient.java](snippets/order-service/src/main/java/com/acme/invest/order/pricing/PricingClient.java)) and create it with `HttpServiceProxyFactory.builderFor(RestClientAdapter.create(restClient))` ([HttpClientsConfig.java](snippets/order-service/src/main/java/com/acme/invest/order/config/HttpClientsConfig.java)). This is a Feign-like experience without Spring Cloud OpenFeign.
- **Boot 4** auto-configures these clients: `@ImportHttpServices(group = "pricing", types = PricingClient.class)` plus `spring.http.serviceclient.pricing.base-url / connect-timeout / read-timeout`.
- Always build from the injected `RestClient.Builder` (it carries observation for traces and `http.client.requests` metrics), and **always set connect and read timeouts**. A missing read timeout plus a hung downstream leads to thread or connection exhaustion.

---

## 5. Data and transactions

### 5.1 Spring Data JPA essentials

- **Repository proxies:** an interface like `OrderRepository extends JpaRepository<Order, UUID>` is implemented at runtime by `SimpleJpaRepository`, plus derived queries (`countByAccountIdAndStatusIn`) and `@Query`. `SimpleJpaRepository` is `@Transactional(readOnly = true)` at class level, and its write methods are `@Transactional`.
- **Persistence context = first-level cache and unit of work.** Managed entities are **dirty-checked** at flush, so no `save()` call is needed after modifying a loaded entity inside a transaction ([OrderWriter.cancel](snippets/order-service/src/main/java/com/acme/invest/order/app/OrderWriter.java)).
- **`save()` on an entity with an assigned ID** calls `merge`, which does an extra SELECT, unless Spring Data can tell the entity is new. A wrapper-typed `@Version` (`Long`, null when new) or implementing `Persistable` fixes it ([Order.java](snippets/order-service/src/main/java/com/acme/invest/order/domain/Order.java)).
- **N+1 queries:** loading N orders, then touching a lazy association, fires N more queries. Fixes: `JOIN FETCH`, `@EntityGraph`, `hibernate.default_batch_fetch_size`, or a DTO projection. Detect it with SQL logging or Hibernate statistics in tests.
- **Open Session In View:** Boot enables it by default and logs a warning. It keeps a connection-bound session open through view rendering and JSON serialization, so lazy loading works in controllers and serializers. Set `spring.jpa.open-in-view=false`: lazy loading in the web layer hides N+1 problems and holds connections longer, which hurts even more with virtual threads.
- **Optimistic locking** (`@Version`) for low-contention aggregates (an order: client cancel vs fill). **Pessimistic** (`@Lock(PESSIMISTIC_WRITE)` = `SELECT ... FOR UPDATE`) for hot rows where retries would spin (a cash balance hit by many fills).
- **Bulk JPQL updates** (`@Modifying`) skip the persistence context, entity callbacks and events. Use `clearAutomatically`, bump the version by hand, and accept that no domain events are produced ([OrderRepository.java](snippets/order-service/src/main/java/com/acme/invest/order/domain/OrderRepository.java)).
- **Batching inserts:** `hibernate.jdbc.batch_size` plus `order_inserts`. `GenerationType.IDENTITY` disables insert batching; use sequences (with a pooled optimizer) or application-assigned UUIDs (prefer time-ordered ones such as UUIDv7 for B-tree locality).
- Schema is owned by **Flyway** (or Liquibase), with `ddl-auto=validate`. Never `update` in prod.

### 5.2 `@Transactional` in depth

**Mechanics.** `TransactionInterceptor` (a proxy) asks the `PlatformTransactionManager` (here `JpaTransactionManager`) to begin a transaction, which binds the `EntityManager`/JDBC connection to the **current thread** through `TransactionSynchronizationManager` (ThreadLocals). Consequences: the transaction does **not** follow work into `@Async` methods, `CompletableFuture`s, parallel streams or virtual threads you start yourself; and only calls through the proxy are transactional (Section 1.6). Since Spring 6.0, class-based proxies also apply `@Transactional` to `protected` and package-private methods, but never to `private` ones.

**Propagation:**

| Propagation | Behaviour | Use |
|---|---|---|
| `REQUIRED` (default) | Join the existing transaction or start one | Almost everything |
| `REQUIRES_NEW` | Suspend the outer one, start an independent one (**a second connection**) | Audit rows that must survive a rollback; work in an AFTER_COMMIT listener. Danger: N concurrent requests each holding 2 connections can **deadlock the pool** |
| `NESTED` | Savepoint inside the outer transaction; inner rollback goes back to the savepoint only | Partial retries inside a batch. Needs savepoint support from the transaction manager |
| `SUPPORTS` / `NOT_SUPPORTED` | Run in one if present / suspend it | Rare |
| `MANDATORY` / `NEVER` | Fail if absent / fail if present | Enforce design: a repository-like class that must be called inside a transaction |

**Isolation:** `DEFAULT` uses the database's default (PostgreSQL: READ COMMITTED). It prevents dirty reads but not lost updates or write skew. For "check then write" logic (cash available -> reserve), use `@Version`, `SELECT ... FOR UPDATE`, a constraint, or `SERIALIZABLE` with retry on serialization failure. Raising isolation globally is rarely the answer.

**Rollback rules:** by default, rollback on `RuntimeException` and `Error` **only**. A checked exception **commits**. Use `rollbackFor = Exception.class` or prefer unchecked domain exceptions. If an inner `REQUIRED` method throws, the shared transaction is marked rollback-only. If the outer method catches the exception and returns normally, the commit fails with `UnexpectedRollbackException`. Catching and swallowing exceptions inside a transaction is a smell.

**`readOnly = true`:** a hint, not a guarantee. With Hibernate it sets flush mode to MANUAL and loads entities read-only (no dirty-checking snapshots, so less memory and CPU). The JDBC connection is flagged read-only, which some drivers or routing DataSources use to go to a replica. It does not stop a native `UPDATE`.

**Boundaries (the senior part):**

- Put transactions in the **application service** layer, one per use case, and keep them **short**.
- **No remote calls inside a transaction.** [OrderService.place](snippets/order-service/src/main/java/com/acme/invest/order/app/OrderService.java) calls pricing-service first, then `OrderWriter.saveNew` opens a short transaction. Otherwise a 2-second pricing timeout holds a DB connection for 2 seconds, and the pool collapses under load.
- No `@Transactional` on controllers. Do not "fix" lazy loading with OSIV or by widening the transaction; fetch what the use case needs.
- Test-managed transactions (`@DataJpaTest` rolls back) can hide flush-time errors. Call `flush()` or use `persistFlushFind`.

**Transactions and events:**

```mermaid
sequenceDiagram
    participant S as OrderService
    participant W as OrderWriter (proxy, @Transactional)
    participant DB as PostgreSQL
    participant L as OrderEventsPublisher (@TransactionalEventListener)
    participant K as Kafka orders.v1
    S->>W: saveNew(cmd)
    W->>DB: BEGIN, INSERT order
    W->>W: publishEvent(OrderPlacedEvent) - held until commit
    W->>DB: COMMIT
    DB-->>W: ok
    W-->>L: AFTER_COMMIT: onOrderPlaced(event)
    L->>K: send(key=orderId)
    Note over L,K: Crash here = event lost -> outbox pattern
```

- `@TransactionalEventListener` phases: `BEFORE_COMMIT` (still inside the transaction, so it can write an outbox row atomically), `AFTER_COMMIT` (default), `AFTER_ROLLBACK`, `AFTER_COMPLETION`.
- If no transaction is active, the event is **dropped** for these listeners unless `fallbackExecution = true`. This is what the self-invocation bug triggers.
- **Since Spring 6.1**, a `@TransactionalEventListener` that is itself `@Transactional` must use `REQUIRES_NEW` or `NOT_SUPPORTED`; startup fails otherwise (`RestrictedTransactionalEventListenerFactory`). In AFTER_COMMIT, the original transaction can no longer be joined.
- `AFTER_COMMIT` + `kafka.send` means **no phantom events** (rolled-back orders are never announced), but events **can be lost** on a crash or send failure. If losing an event is unacceptable (it is, for order lifecycle in a broker), write an **outbox row in the same transaction** and relay it (a poller or Debezium CDC); see `../03-kafka-event-driven/`. Spring Modulith's event publication registry is an off-the-shelf variant of the same idea.

### 5.3 Caching abstraction

`@EnableCaching` + `@Cacheable("instruments")`, `@CachePut`, `@CacheEvict`. Proxy-based (self-invocation again). Providers: Caffeine (local, fastest, per instance) or Redis (shared, network hop, survives deploys).

- Cache **reference data** (instrument metadata, trading calendars, FX currency lists). Do not cache prices, balances or positions unless you can state the staleness you accept, and enforce it with a TTL.
- `@Cacheable(sync = true)` prevents a stampede of concurrent loads for the same key in one instance.
- Inside a transaction, a `@CacheEvict` or `@CachePut` can expose uncommitted data or evict before a rollback. `TransactionAwareCacheManagerProxy` defers cache writes until after commit.
- Cache **DTOs or records**, never managed JPA entities (detached proxies, lazy fields, mutable shared state).
- Expose hit/miss metrics (Caffeine `recordStats()`, Micrometer binds them) and alert on a hit ratio that collapses.

### 5.4 Alternatives to Spring Data JPA

| Option | Strength | Weakness | When |
|---|---|---|---|
| `JdbcClient` (Boot 3.2+) / `JdbcTemplate` | Plain SQL, no magic, fast, fluent API | Manual mapping | Simple tables, dedupe/outbox tables (used in `OrderWriter.applyFill`) |
| Spring Data JDBC | Aggregate-oriented repositories, no lazy loading, no dirty checking, predictable SQL | Fewer features than JPA | DDD aggregates where JPA's magic is a liability |
| jOOQ | Type-safe SQL generated from the schema, great for complex reporting queries | Code generation step; commercial license for some databases | Query-heavy services, reporting |
| R2DBC / Spring Data R2DBC | Reactive, non-blocking | Reactive everywhere; less mature than JDBC | WebFlux stacks |
| AWS SDK v2 DynamoDB Enhanced Client / Spring Cloud AWS `DynamoDbTemplate` | Native DynamoDB modelling | Not relational | Key-value access patterns (see the DynamoDB chapter) |

---

## 6. Messaging (brief)

The spring-kafka container model in one breath ([ExecutionsListener.java](snippets/order-service/src/main/java/com/acme/invest/order/app/ExecutionsListener.java)): a bean post-processor finds `@KafkaListener` methods and registers endpoints in the `KafkaListenerEndpointRegistry`. Each gets a `ConcurrentMessageListenerContainer` that creates `concurrency` child containers, **each owning one `KafkaConsumer` on its own thread** (consumers are not thread-safe, so effective parallelism is at most the number of partitions). The container polls, invokes the listener, and commits offsets according to `AckMode` (default `BATCH`, after the records returned by a poll are processed). Exceptions go to the `CommonErrorHandler`: `DefaultErrorHandler` retries with back-off, then hands the record to a recoverer such as `DeadLetterPublishingRecoverer`. Boot wires a `CommonErrorHandler` bean into its auto-configured container factory. Containers are `SmartLifecycle` beans, so they start after the context refreshes and stop gracefully on shutdown. With virtual threads enabled, Boot gives the listener containers a virtual-thread executor.

Two rules that link to this chapter: delivery is at-least-once, so consumers must be **idempotent** (`processed_executions` dedupe table in the same transaction as the state change); and use `ErrorHandlingDeserializer` so a poison message reaches the error handler instead of failing every poll forever. The deep dive (ordering, rebalancing, exactly-once, outbox, DLT design) is in `../03-kafka-event-driven/`.

---

## 7. Security

### 7.1 Spring Security 6 filter chain

```mermaid
flowchart LR
    A[Request] --> B[DelegatingFilterProxy<br/>Servlet filter bridging to Spring]
    B --> C[FilterChainProxy]
    C -->|first SecurityFilterChain whose matcher matches| D[actuatorChain @Order 1]
    C --> E[apiChain @Order 2]
    E --> F[SecurityContextHolderFilter]
    F --> G[HeaderWriterFilter]
    G --> H[CorsFilter]
    H --> I[CsrfFilter - disabled for bearer API]
    I --> J[BearerTokenAuthenticationFilter<br/>JwtDecoder: signature via JWKS, exp, iss, aud]
    J --> K[ExceptionTranslationFilter<br/>401 or 403]
    K --> L[AuthorizationFilter<br/>authorizeHttpRequests rules]
    L --> M[DispatcherServlet -> controller proxy<br/>@PreAuthorize method security]
```

What changed in Security 6 (Boot 3): `WebSecurityConfigurerAdapter` is gone, replaced by `SecurityFilterChain` beans; `authorizeHttpRequests` (`AuthorizationManager`-based) replaces `authorizeRequests`; `requestMatchers` replaces `antMatchers`/`mvcMatchers`; `@EnableMethodSecurity` replaces `@EnableGlobalMethodSecurity`; the lambda DSL is the standard. Security 7 (Boot 4) finishes the clean-up (the old `and()` chaining is gone); check its migration guide before upgrading.

### 7.2 Resource server with JWT

[SecurityConfig.java](snippets/order-service/src/main/java/com/acme/invest/order/config/SecurityConfig.java):

- `spring.security.oauth2.resourceserver.jwt.issuer-uri` lets Boot discover the issuer's JWKS URL and validate **signature, `exp`/`nbf` and `iss`** locally, with no call to the authorization server per request. Keys are cached and refreshed by `kid`. Add `audiences` so a token minted for another API is rejected.
- Scopes in `scope`/`scp` become `SCOPE_xxx` authorities. URL rules give coarse checks ("may call POST /orders"), and the chain **denies by default** (`anyRequest().denyAll()`).
- **Ownership is method security:** `@PreAuthorize("@accountAccess.owns(authentication, #request.accountId())")` compares the account in the request with the `account_ids` claim. Putting the rule in a bean ([AccountAccess.java](snippets/order-service/src/main/java/com/acme/invest/order/web/AccountAccess.java)) keeps the SpEL short and makes the rule unit-testable. The query also filters by `accountId`, as defence in depth: `findByOrderIdAndAccountId`.
- Separate chain for Actuator, ordered first: health, info and prometheus are open on the **internal** management port; everything else needs an ops scope.
- Service-to-service calls use the client-credentials flow (`OAuth2ClientHttpRequestInterceptor` on the `RestClient`).

### 7.3 CSRF and CORS for APIs

- **CSRF** exploits the browser **automatically sending cookies**. A stateless API that authenticates with an `Authorization: Bearer` header is not exposed to it, so disabling CSRF there is correct, not lazy. If the token lives in a cookie (backend-for-frontend), CSRF protection must stay on.
- **CORS** is a **browser** relaxation of the same-origin policy, not a security control for your API (curl ignores it). Configure an explicit origin list, methods, allowed and exposed headers (`Idempotency-Key`, `Location`, `Retry-After`) and a preflight `maxAge`. Never use `*` together with credentials. Configure CORS **in Spring Security** (`.cors(...)`), so preflight `OPTIONS` requests are answered before authentication rejects them.

---

## 8. Async, scheduling, resilience, shutdown

### 8.1 `@Async`

`@EnableAsync` plus `@Async` on a **public method of another bean** (proxy again). It runs on `applicationTaskExecutor` (since 3.5 that is the only name; the old `taskExecutor` alias is gone). That executor is a `ThreadPoolTaskExecutor` (core 8, unbounded queue by default, so set `queue-capacity`) or, with virtual threads, an unpooled `SimpleAsyncTaskExecutor`. Pitfalls: exceptions from `void` methods are lost unless you configure an `AsyncUncaughtExceptionHandler`; the caller's **transaction and SecurityContext do not propagate**; MDC and trace context need a `TaskDecorator` (Boot applies a `TaskDecorator` bean; `ContextPropagatingTaskDecorator`, Spring 6.1+, in [AsyncConfig.java](snippets/order-service/src/main/java/com/acme/invest/order/config/AsyncConfig.java)). For work that must not be lost, `@Async` is the wrong tool: it lives in memory and dies with the pod. Use Kafka or SQS.

### 8.2 Scheduling and ShedLock

- `@Scheduled(fixedRate | fixedDelay | cron)`. `fixedRate` can pile up if runs take longer than the interval; `fixedDelay` waits between the end of one run and the start of the next. Spring cron has **6 fields** (seconds first). Set `zone`.
- Without virtual threads, the default scheduler has **one thread**: a slow job delays all the others.
- `@Scheduled` runs on **every instance**. With 4 pods, the expiry job runs 4 times. **ShedLock** (`@SchedulerLock`) takes a lock row in a shared store, so only one instance runs each execution ([ExpireStaleOrdersJob.java](snippets/order-service/src/main/java/com/acme/invest/order/app/ExpireStaleOrdersJob.java), [SchedulingConfig.java](snippets/order-service/src/main/java/com/acme/invest/order/config/SchedulingConfig.java)). `lockAtMostFor` is the safety net when a node dies (set it well above the normal run time); `lockAtLeastFor` stops a quick run from being repeated by a node whose clock fires slightly later; `usingDbTime()` avoids clock skew between pods. ShedLock skips runs; it is not a queue, not leader election and not a workflow engine. Version check (README, late 2026): ShedLock 7.x supports Spring 6.2/7.0 and Boot 3.4, 3.5 and 4.x.
- Alternatives: a Kubernetes `CronJob` or EventBridge Scheduler (job outside the service), Quartz in clustered mode (persistent triggers, misfire handling), or db-scheduler.

### 8.3 Resilience4j integration

[PricingGateway.java](snippets/order-service/src/main/java/com/acme/invest/order/pricing/PricingGateway.java) and the `resilience4j.*` block in `application.yml`:

- **Timeouts first** (on the HTTP client). Without them, nothing else works.
- **Retry:** only idempotent operations, only transient errors (I/O, 5xx), few attempts, exponential back-off with jitter. Retries multiply load across layers (3 layers x 3 attempts = 27 calls), so retry at one layer.
- **Circuit breaker:** CLOSED -> OPEN when the failure or slow-call rate crosses a threshold over a sliding window -> HALF_OPEN after a wait, probing with a few calls. It protects the caller's resources and gives the downstream room to recover. Ignore 4xx (an unknown ISIN is not an outage).
- **Bulkhead / rate limiter / time limiter** for concurrency caps, call rates and async timeouts.
- **Aspect order:** by default `Retry ( CircuitBreaker ( RateLimiter ( TimeLimiter ( Bulkhead ( call ) ) ) ) )`. Retry is outermost, so the **fallback sits on `@Retry`**: a fallback on the circuit breaker would turn the I/O exception into a domain exception before Retry ever saw it. `CallNotPermittedException` is in the retry ignore list (fail fast while the breaker is open).
- **Fallback semantics in a broker:** fail closed. Pricing an order with a cached or invented price is worse than a 503 with `Retry-After`.
- **Spring Framework 7 (Boot 4)** ships `@Retryable`, `@ConcurrencyLimit` and `RetryTemplate` in core (`@EnableResilientMethods`). That is enough for simple retries and concurrency caps (especially with virtual threads), with no extra library; circuit breakers still need Resilience4j.

### 8.4 Graceful shutdown on Kubernetes

Since **Boot 3.4 graceful shutdown is the default** (`server.shutdown=graceful`; set `immediate` to opt out). On SIGTERM:

1. Boot marks readiness as `REFUSING_TRAFFIC`. Meanwhile Kubernetes removes the pod from Service endpoints **asynchronously**, so add a short `preStop` sleep (a few seconds) so the load balancer stops sending traffic before the server stops accepting it.
2. The web server stops accepting new requests and waits for in-flight ones, up to `spring.lifecycle.timeout-per-shutdown-phase` (set it explicitly, below `terminationGracePeriodSeconds`).
3. Other `SmartLifecycle` beans stop by phase: Kafka listener containers finish the current batch and commit offsets, and schedulers stop.
4. Singletons are destroyed: `@PreDestroy`, then pools (Hikari) close.

Use the **exec form** `ENTRYPOINT` so Java is PID 1 and receives SIGTERM.

---

## 9. AOP with a real example

Vocabulary: an **aspect** is a module of cross-cutting behaviour; **advice** is the code that runs (`@Before`, `@AfterReturning`, `@AfterThrowing`, `@After`, `@Around`); a **pointcut** chooses where (`@annotation(idempotent)`, `execution(* com.acme..*Service.*(..))`); a **join point** is the concrete method call; **weaving** links them. Spring AOP weaves at runtime with proxies (method execution join points on Spring beans only). AspectJ weaves bytecode at compile or load time (any join point, no self-invocation problem, more build complexity).

**Example: `@Idempotent` for POST /orders** ([IdempotencyAspect.java](snippets/acme-idempotency-spring-boot-starter/src/main/java/com/acme/invest/idempotency/IdempotencyAspect.java)). A mobile client times out after placing an order and retries. Without protection, that is **two orders**. The aspect:

1. Reads `Idempotency-Key`, scopes it by principal + method + URI, and hashes the `@RequestBody` into a fingerprint.
2. `INSERT ... ON CONFLICT DO NOTHING` an `IN_PROGRESS` row (auto-committed, **outside** the business transaction, so a concurrent duplicate sees it).
3. Uses a sealed result type plus a pattern-matching `switch`: `Acquired` -> run and store the JSON response; `AlreadyCompleted` -> **replay** it (deserialized to the method's generic return type) with an `Idempotent-Replayed: true` header; `InProgress` -> 409; `FingerprintMismatch` -> 409 (same key, different body: a client bug).
4. On failure, releases the key so the client can retry.

**Ordering:** `@PreAuthorize` runs first (outer), then idempotency, then `@Transactional` (innermost, `LOWEST_PRECEDENCE`). The order is configurable through `acme.idempotency.order`.

**Its honest limit:** a crash between the business commit and `complete()` leaves the key `IN_PROGRESS` until it expires. For orders, also put a client order ID under a `UNIQUE` constraint in the same transaction as the insert.

An `@Audited` aspect follows the same pattern and is a common interview variant:

```java
@Aspect
@Component
class AuditAspect {
    private final AuditLog auditLog;
    AuditAspect(AuditLog auditLog) { this.auditLog = auditLog; }

    @AfterReturning(pointcut = "@annotation(audited)", returning = "result")
    void audit(JoinPoint jp, Audited audited, Object result) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        auditLog.record(audited.action(), auth == null ? "system" : auth.getName(), jp.getArgs(), result);
    }
}
```

For regulated audit (who changed which order, when), prefer writing the audit record **in the same transaction** (or emitting it through the outbox) over a fire-and-forget aspect, and never log full payloads that contain personal data.

---

## 10. Testing

### 10.1 What to use when

| Tool | Loads | Speed | Use for |
|---|---|---|---|
| Plain JUnit + Mockito | Nothing | ms | Domain logic (`OrderStatus` transitions, `Money`), services with mocked ports |
| `@WebMvcTest(OrderController.class)` | MVC infrastructure, the controller, advice, filters, Security; **no** services or repositories | fast | HTTP mapping, validation, ProblemDetail bodies, authN/authZ ([OrderControllerWebMvcTest](snippets/order-service/src/test/java/com/acme/invest/order/web/OrderControllerWebMvcTest.java)) |
| `@DataJpaTest` | JPA, repositories, Flyway, DataSource; each test rolled back | medium | Queries, mappings, constraints, against **real PostgreSQL** via Testcontainers ([OrderRepositoryDataJpaTest](snippets/order-service/src/test/java/com/acme/invest/order/domain/OrderRepositoryDataJpaTest.java)) |
| `@JsonTest` | Jackson config only | fast | Locking the wire contract ([OrderResponseJsonTest](snippets/order-service/src/test/java/com/acme/invest/order/web/OrderResponseJsonTest.java)) |
| Others | `@WebFluxTest`, `@JdbcTest`, `@DataJdbcTest`, `@RestClientTest` (mock server for HTTP clients) | | |
| `@SpringBootTest` + Testcontainers | Everything | seconds | Wiring that slices cannot prove: transactions + events + Kafka ([OrderPlacementIntegrationTest](snippets/order-service/src/test/java/com/acme/invest/order/OrderPlacementIntegrationTest.java)) |
| `ApplicationContextRunner` | Chosen auto-configs | fast | Starters and auto-configurations |

### 10.2 The cost of `@SpringBootTest` and context caching

The Spring TestContext framework **caches application contexts** across test classes in the same JVM (LRU, default max 32, `spring.test.context.cache.maxSize`). The cache key includes the configuration classes, active profiles, `@TestPropertySource`/`@DynamicPropertySource`, **bean overrides (`@MockitoBean`, `@MockitoSpyBean`, `@TestBean`)**, context customizers and more. So:

- Each distinct combination of mocks, properties or profiles means **a new context**: a new startup, a new Hikari pool, maybe new containers. Ten integration tests with ten different `@MockitoBean` sets = ten contexts.
- Standardise: one base class or meta-annotation for integration tests, with the same `@Import`, profile and mock set.
- `@DirtiesContext` throws the context away. Treat it as a last resort.
- Cached contexts keep running (schedulers, Kafka consumers) while other tests run. Disable background jobs in the test profile (`acme.scheduling.enabled=false`). Spring Framework 7 adds context **pausing** for cached contexts.

### 10.3 `@MockitoBean` (replacement for `@MockBean`)

Spring Framework 6.2 (Boot 3.4) introduced `@MockitoBean` / `@MockitoSpyBean` in the core test framework. Boot's `@MockBean`/`@SpyBean` were **deprecated in 3.4 and removed in 4.0**. They are not drop-in identical: `@MockitoBean` works on test-class fields, **not on fields of `@Configuration` classes**. Plain unit tests use Mockito's `@Mock` with `MockitoExtension`.

### 10.4 Testcontainers with `@ServiceConnection`

Since Boot 3.1, `@ServiceConnection` on a container (a static `@Container` field or a `@Bean` method) makes Boot create `ConnectionDetails` beans (JDBC URL, Kafka bootstrap servers, ...) directly from the container. No more `@DynamicPropertySource` plumbing. Two styles:

- `static @Container @ServiceConnection` fields in the test class (good for a slice: [OrderRepositoryDataJpaTest](snippets/order-service/src/test/java/com/acme/invest/order/domain/OrderRepositoryDataJpaTest.java)).
- **Containers as beans** in a shared `@TestConfiguration` ([TestcontainersConfiguration](snippets/order-service/src/test/java/com/acme/invest/order/TestcontainersConfiguration.java)): their lifecycle follows the cached context, so they are shared and shut down in order. The same class can start the app locally: `SpringApplication.from(OrderServiceApplication::main).with(TestcontainersConfiguration.class).run(args)`.

Use the real database. H2 "PostgreSQL mode" does not support the same SQL (`ON CONFLICT`, partial indexes, `TIMESTAMPTZ` semantics) and lets bugs through. Boot 4 moves to Testcontainers 2 (new packages such as `org.testcontainers.postgresql.PostgreSQLContainer`).

### 10.5 Test configuration hygiene

- `src/test/resources/application-test.yml` or a `test` profile document. Keep it small and do not duplicate prod config.
- `@TestConfiguration` classes are **not** picked up by component scan. Import them explicitly.
- Inject a `Clock` and use `Clock.fixed(...)` in tests instead of sleeping or relying on "now".
- For absence assertions (an event must NOT be published), poll for a bounded time. For presence, use Awaitility rather than `Thread.sleep`.
- Boot 4: `@SpringBootTest` no longer auto-configures MockMvc or `TestRestTemplate`; add `@AutoConfigureMockMvc` (or the new `RestTestClient`).

---

## 11. Production readiness

### 11.1 Actuator and observability

- **Health:** `/actuator/health/liveness` should answer one question, "is this JVM broken beyond repair?". It must **not** include the database: a DB outage would make Kubernetes restart every pod and turn a degraded service into an outage. `/readiness` answers "can I take traffic now?" and can include critical dependencies. Probes are auto-enabled on Kubernetes (and enabled by default in Boot 4).
- **Metrics:** Micrometer to Prometheus/CloudWatch/OTLP. Out of the box: `http.server.requests` (with percentiles if enabled), `http.client.requests`, JVM, Hikari pool (`hikaricp.connections.pending` is the early warning with virtual threads), Kafka, executors. Add business metrics: orders placed or rejected by `reasonCode`, pricing fallbacks.
- **Tracing:** Micrometer Observation + Micrometer Tracing (OpenTelemetry bridge) propagates W3C trace context through MVC, `RestClient`, Kafka and `@Async` (with the context-propagating decorator). Boot 4 adds `spring-boot-starter-opentelemetry`.
- **Logs:** structured JSON (Boot 3.4+: `logging.structured.format.console=ecs|logstash|gelf`) with `traceId`/`spanId` from MDC.
- Expose only what you need (`health,info,prometheus`), put Actuator on a separate management port, and remember that `heapdump` access defaults to `NONE` since 3.5 for a reason: a heap dump contains secrets and personal data.

### 11.2 Build: Maven vs Gradle

| | Maven | Gradle (Kotlin DSL) |
|---|---|---|
| Model | Declarative XML, fixed lifecycle | Programmable build, task graph |
| Speed | Fine; incremental builds limited | Incremental + build cache + configuration cache = faster on big builds |
| Boot integration | `spring-boot-starter-parent` or BOM import, `spring-boot-maven-plugin` (`repackage`, `build-image`, `process-aot`) | `org.springframework.boot` plugin + `io.spring.dependency-management` or `platform(...)` BOM, `bootJar`, `bootBuildImage` |
| Pick when | Convention matters more than flexibility; most enterprise Java teams | Multi-module monorepos, custom build logic, build speed matters |

**Dependency management:** the Boot BOM (`spring-boot-dependencies`) pins a tested set of versions for hundreds of libraries. Override with a property (`<jackson-bom.version>`), never by hard-coding a version on a single artifact. Add third-party BOMs (`spring-cloud-aws-dependencies`) for families of modules. Check for conflicts with `mvn dependency:tree` / `gradle dependencyInsight`.

### 11.3 Container images

- **Layered jars:** Boot splits the fat jar into `dependencies`, `spring-boot-loader`, `snapshot-dependencies` and `application` layers. A code change re-pushes only the small `application` layer.
- **Buildpacks** (`spring-boot:build-image`): no Dockerfile, reproducible, JVM memory calculator included, easy base-image patching (rebase). Since 3.5 the default builder is `paketobuildpacks/builder-noble-java-tiny` (no shell in the image).
- **Dockerfile** ([Dockerfile](snippets/order-service/Dockerfile)): full control. A multi-stage build: build -> `java -Djarmode=tools -jar app.jar extract --layers` -> CDS training run -> JRE base image, non-root user, layers copied from least to most frequently changing, exec-form `ENTRYPOINT`.
- **Jib:** builds images from Maven/Gradle without a Docker daemon.

### 11.4 JVM memory in containers

The JVM is container-aware: it reads the cgroup memory and CPU limits. **Size the heap as a percentage** (`-XX:MaxRAMPercentage=75` is a common start) and leave room for non-heap memory: metaspace, code cache, thread stacks (fewer with virtual threads, but carrier threads and their stacks still exist), direct buffers (Netty, Kafka clients), GC overhead. The OOM-killer kills the **container** (exit 137, no Java stack trace) when the total exceeds the limit, even though the heap was fine. Measure with Native Memory Tracking under real load. Set memory **request = limit** for predictable behaviour. Add `-XX:+ExitOnOutOfMemoryError` so a broken JVM restarts instead of limping on. CPU limits change GC ergonomics and the default parallelism: a 1-CPU container gets SerialGC, which is rarely what you want for a service.

### 11.5 Startup time: lazy init, CDS, AOT cache, native image, CRaC

| Technique | Gain | Cost / trade-off |
|---|---|---|
| `spring.main.lazy-initialization=true` | Faster startup | Errors move from startup to the first request; first-request latency. Fine for dev, risky in prod |
| **CDS** (class data sharing; Boot 3.3+ docs) | Typically a solid startup reduction | Training run at build time (`-XX:ArchiveClassesAtExit`, `-Dspring.context.exit=onRefresh`); the archive is tied to the exact JDK and jar |
| **AOT cache** (Project Leyden, **Java 25+**) | More than CDS (also caches linked/profiled state) | Same training-run model (`-XX:AOTCacheOutput=app.aot`, run with `-XX:AOTCache=app.aot`); needs the extracted jar layout |
| Spring AOT on the JVM (`-Dspring.aot.enabled=true`) | Some startup gain from precomputed bean definitions | Build-time processing; the conditions are frozen at build time (profiles and `@ConditionalOnProperty` cannot change at runtime) |
| **GraalVM native image** | Starts in tens of milliseconds, low RSS | Long builds, closed-world assumption (reflection/proxies need hints), no JIT so lower peak throughput on long-running services, harder profiling, library compatibility. Best for scale-to-zero, Lambda or CLIs, not for a steady-state order service |
| CRaC (checkpoint/restore, Boot 3.2+) | Restore an already-warmed JVM | Needs a CRaC-enabled JDK and careful handling of open resources and secrets in the snapshot |

For a Kubernetes service with rolling deploys, startup time matters for scale-out and deploy speed, not for user latency. CDS (or the AOT cache on Java 25) gives most of the win for little risk.

### 11.6 Twelve-factor checklist for order-service

1. **One codebase**, many deploys: one image promoted dev -> prod.
2. **Dependencies** declared and pinned by the BOM.
3. **Config in the environment:** env vars, Parameter Store, Secrets Manager. No per-environment profiles full of values.
4. **Backing services** (Postgres, Kafka, pricing-service) are attached resources addressed by URL.
5. **Build, release, run** separated: CI builds the image, deploy attaches config.
6. **Stateless processes:** no session state, no local files; idempotency and locks live in the DB.
7. **Port binding:** embedded Tomcat on `server.port`.
8. **Concurrency** by scaling pods (and virtual threads inside each one).
9. **Disposability:** fast startup (CDS), graceful shutdown, idempotent consumers.
10. **Dev/prod parity:** Testcontainers or Docker Compose with the same Postgres and Kafka versions.
11. **Logs** as event streams: JSON to stdout.
12. **Admin processes:** Flyway migrations and one-off jobs as separate runs of the same image.

### 11.7 Upgrading strategy

- **One minor version at a time** (3.3 -> 3.4 -> 3.5 -> 4.0). Read each release's notes and migration guide. Deprecated APIs are usually removed two minors later.
- Before a major: get to the latest minor, **remove all deprecation warnings**, and run with `spring-boot-properties-migrator` (it reports renamed and removed properties at startup; remove it afterwards). OpenRewrite recipes automate much of the mechanical work (javax -> jakarta, Security DSL, Boot 4 starter renames).
- Upgrade the ecosystem together: Spring Cloud release train, Spring Cloud AWS, Resilience4j, ShedLock and Testcontainers, checking compatibility matrices.
- Safety net: good test coverage on wiring (slices + integration), **contract tests** for APIs and events, then canary deploys watching error rates and latency.
- Stay inside OSS support. 3.5 OSS support ended 2026-06-30, and 4.0's ends 2026-12-31 (check spring.io/projects/spring-boot#support). Being two majors behind turns a routine upgrade into a project.

---

## 12. Snippet index

Spring Boot **3.5.x**, Java 21, base package `com.acme.invest`. The pure-Java parts (`Money`, `OrderStatus`, `Quote`, `IdempotencyStore`, `ProxyDemo`) were compiled and run with JDK 21. The Spring parts could not be compiled offline (no access to Maven Central from the authoring sandbox): treat them as carefully written but unbuilt.

| File | Shows |
|---|---|
| [order-service/pom.xml](snippets/order-service/pom.xml) | Boot parent, BOM import (Spring Cloud AWS), starters, Resilience4j, ShedLock, Testcontainers, Buildpacks config |
| [application.yml](snippets/order-service/src/main/resources/application.yml) | Virtual threads, Hikari as the limit, OSIV off, Kafka serdes, JWT, Actuator, Resilience4j, profiles `local`/`prod`/`test`, AWS imports |
| [V1__orders.sql](snippets/order-service/src/main/resources/db/migration/V1__orders.sql) | Orders, dedupe, idempotency and ShedLock tables |
| [OrderServiceApplication.java](snippets/order-service/src/main/java/com/acme/invest/order/OrderServiceApplication.java) | Thin main class, `@ConfigurationPropertiesScan`, `Clock` bean |
| [OrderServiceProperties.java](snippets/order-service/src/main/java/com/acme/invest/order/config/OrderServiceProperties.java) | `@ConfigurationProperties` record + validation |
| [HttpClientsConfig.java](snippets/order-service/src/main/java/com/acme/invest/order/config/HttpClientsConfig.java) | `RestClient` with timeouts + HTTP interface client |
| [SecurityConfig.java](snippets/order-service/src/main/java/com/acme/invest/order/config/SecurityConfig.java) | Two `SecurityFilterChain`s, JWT resource server, method security, CORS |
| [AsyncConfig.java](snippets/order-service/src/main/java/com/acme/invest/order/config/AsyncConfig.java) | `@EnableAsync` + context propagation |
| [SchedulingConfig.java](snippets/order-service/src/main/java/com/acme/invest/order/config/SchedulingConfig.java) / [ExpireStaleOrdersJob.java](snippets/order-service/src/main/java/com/acme/invest/order/app/ExpireStaleOrdersJob.java) | `@Scheduled` + ShedLock |
| [OrderService.java](snippets/order-service/src/main/java/com/acme/invest/order/app/OrderService.java) / [OrderWriter.java](snippets/order-service/src/main/java/com/acme/invest/order/app/OrderWriter.java) | Remote call outside the transaction, short transactions in a separate bean, idempotent consumer |
| [SelfInvokingOrderService.java](snippets/order-service/src/main/java/com/acme/invest/order/antipattern/SelfInvokingOrderService.java) | The self-invocation bug and the four fixes |
| [OrderEventsPublisher.java](snippets/order-service/src/main/java/com/acme/invest/order/app/OrderEventsPublisher.java) | `@TransactionalEventListener(AFTER_COMMIT)` -> Kafka |
| [ExecutionsListener.java](snippets/order-service/src/main/java/com/acme/invest/order/app/ExecutionsListener.java) | `@KafkaListener` + container model notes |
| [PricingGateway.java](snippets/order-service/src/main/java/com/acme/invest/order/pricing/PricingGateway.java) | Resilience4j retry + circuit breaker, fallback placement |
| [OrderController.java](snippets/order-service/src/main/java/com/acme/invest/order/web/OrderController.java) / [ApiExceptionHandler.java](snippets/order-service/src/main/java/com/acme/invest/order/web/ApiExceptionHandler.java) | Thin controller, `@PreAuthorize`, `@Idempotent`, ProblemDetail |
| [acme-idempotency-spring-boot-starter/](snippets/acme-idempotency-spring-boot-starter/) | Custom auto-configuration, starter POM, AOP aspect, SPI |
| [Tests](snippets/order-service/src/test/java/com/acme/invest/order/) | `@WebMvcTest`, `@DataJpaTest` + `@ServiceConnection`, `@JsonTest`, `@SpringBootTest` + containers as beans |
| [Dockerfile](snippets/order-service/Dockerfile) | Multi-stage, layered extract, CDS, non-root, memory flags |
| [proxy-demo/ProxyDemo.java](snippets/proxy-demo/ProxyDemo.java) | Runnable self-invocation demo |

---

## 13. Common mistakes / red flags

- Calling a `@Transactional`, `@Cacheable`, `@Async`, `@Retryable` or `@PreAuthorize` method on `this` and believing it is advised.
- `@Transactional` on `private` methods, `final` methods or `final` classes (CGLIB cannot override them).
- Remote HTTP calls, Kafka sends or sleeps **inside** a DB transaction.
- Expecting a checked exception to roll back. Catching an exception inside a transaction and then wondering about `UnexpectedRollbackException`.
- `REQUIRES_NEW` in a hot path with a small pool: connection-pool deadlock.
- Publishing to Kafka inside the transaction (phantom events on rollback) or AFTER_COMMIT without an outbox for events that must not be lost.
- OSIV left on; lazy loading in controllers or Jackson; N+1 found in production.
- `ddl-auto=update` outside a laptop; H2 standing in for PostgreSQL in tests.
- Field injection; 10-parameter constructors hidden behind it; circular dependencies "fixed" with `allow-circular-references=true`.
- `@Configuration` + `@Bean` methods calling each other with `proxyBeanMethods=false` (two instances).
- Auto-configuration classes in a component-scanned package; `@ConditionalOnBean` in user configuration.
- `@Value` sprinkled everywhere instead of validated `@ConfigurationProperties`; secrets in `application.yml`, the image or git.
- A profile per environment full of values (`application-uat.yml`) instead of environment-provided config.
- No timeouts on `RestClient`/`WebClient`; retries on non-idempotent POSTs; retries at every layer.
- A circuit-breaker fallback that returns stale or default prices.
- Turning on virtual threads and expecting more throughput while the Hikari pool stays at 10 and no downstream limit exists.
- `@Scheduled` jobs in a multi-instance deployment without ShedLock (or an external scheduler).
- `@ExceptionHandler(Exception.class)` swallowing `AccessDeniedException` and leaking stack traces.
- `permitAll()` by default instead of deny by default; CORS `*` with credentials; CSRF disabled on a cookie-authenticated app.
- Liveness probe that checks the database.
- Every integration test with a different `@MockitoBean` set (one context per test class, a slow build); `@DirtiesContext` everywhere.
- Heap sized with `-Xmx` equal to the container limit (OOM-kill); shell-form `ENTRYPOINT` (no SIGTERM, no graceful shutdown).
- Skipping minor versions on upgrade, or running out of OSS support.

---

## 14. Interview questions

**1. What happens when a Spring Boot application starts?**
`SpringApplication.run` creates the `Environment` (property sources, profiles, config data imports), then the `ApplicationContext`. It registers bean definitions from component scanning and `@Configuration` classes, then (deferred) the auto-configurations whose conditions match. `BeanFactoryPostProcessor`s run, singletons are instantiated with their dependencies, and `BeanPostProcessor`s apply `@PostConstruct` and wrap beans in AOP proxies. `SmartLifecycle` beans then start (embedded web server, Kafka containers), runners execute, and `ApplicationReadyEvent` is published, which flips readiness to accepting traffic.

**2. Why does `@Transactional` not work when I call the method from the same class?**
Spring AOP is proxy-based. Callers outside the bean hold the proxy, which runs the transaction interceptor and then calls the target. Inside the target, `this.method()` is a plain Java call that never passes through the proxy. Fixes: move the method to another bean (best), `TransactionTemplate`, a self-injected proxy, or AspectJ weaving. The same applies to `@Cacheable`, `@Async`, `@Retryable` and `@PreAuthorize`.

**3. JDK dynamic proxy vs CGLIB?**
A JDK proxy implements the bean's interfaces, so it can only be injected by interface. CGLIB generates a subclass, so it can be injected by class but cannot advise final or private methods. Boot defaults to CGLIB (`proxy-target-class=true`) to avoid "cannot inject by class" surprises.

**4. `@Configuration` vs `@Component` with `@Bean` methods?**
In a full `@Configuration` class, CGLIB intercepts `@Bean` method calls so they return the container singleton. In lite mode (`@Component` or `proxyBeanMethods=false`) a direct call creates a new, unmanaged instance. Best practice: `proxyBeanMethods=false` and dependencies as method parameters, which is what Boot does for startup and native-image reasons.

**5. How does auto-configuration decide what to create, and how do you override it?**
`@EnableAutoConfiguration` loads candidates from `AutoConfiguration.imports` in every jar, filters them by conditions (class present, bean missing, property set, web type), orders them, and processes them after user configuration. Override by defining your own bean (`@ConditionalOnMissingBean` backs off), by setting properties, or by excluding the class. Debug with `--debug` (the conditions report) or `/actuator/conditions`.

**6. How would you build a company starter?**
An `@AutoConfiguration` class with `@ConditionalOnClass`/`@ConditionalOnProperty`, `@ConditionalOnMissingBean` on every bean, ordered after the auto-configs it depends on, registered in `AutoConfiguration.imports`, with `@ConfigurationProperties` and the configuration processor for metadata, optional dependencies, a BOM import instead of the parent, named `xxx-spring-boot-starter`, and tested with `ApplicationContextRunner`.

**7. Property precedence: env var vs `application.yml` vs command line?**
Command-line args beat system properties, which beat OS env vars, which beat config files; profile-specific files beat default files, and files outside the jar beat those inside. Imported config data overrides the file that imports it. That is why environment-provided values override packaged defaults without rebuilding.

**8. How do you manage secrets in a Spring Boot service on AWS?**
No secrets in git, the image or properties. Use Spring Cloud AWS `spring.config.import=aws-secretsmanager:...` (JSON keys become properties, IAM role credentials, fail fast if missing), or have Kubernetes mount them (External Secrets / CSI) and read them with `configtree:`. Handle rotation at the driver level or with IAM database auth, and keep `/actuator/env` masked and internal.

**9. Explain propagation `REQUIRED` vs `REQUIRES_NEW` vs `NESTED`, with a risk for each.**
`REQUIRED` joins: an inner failure marks the whole transaction rollback-only (watch for `UnexpectedRollbackException`). `REQUIRES_NEW` suspends the outer and takes a second connection: it is independent, but can deadlock the pool under load. `NESTED` uses a savepoint in the same connection: a partial rollback, if the transaction manager supports savepoints.

**10. A service method throws a checked exception. Is the transaction rolled back?**
No. By default only unchecked exceptions and errors roll back. Use `rollbackFor`, or model business failures as unchecked exceptions.

**11. How do you publish an event to Kafka only if the DB transaction commits, and what is the remaining risk?**
Publish a Spring event inside the transaction and send to Kafka from a `@TransactionalEventListener(phase = AFTER_COMMIT)`. That avoids phantom events, but a crash or send failure after the commit loses the event. If that is unacceptable, write an outbox row in the same transaction and relay it asynchronously (poller or CDC), with idempotent consumers.

**12. What changes with virtual threads in Spring Boot, and what does not?**
`spring.threads.virtual.enabled=true` puts Tomcat request handling, `@Async`, scheduling and Kafka/Rabbit listeners on virtual threads. Blocking I/O no longer ties up a platform thread, so imperative MVC + JDBC scales for I/O-bound loads without going reactive. It does not add DB connections or downstream capacity (the pool becomes the limit, so add bulkheads), does not help CPU-bound work, and pinning (native frames; `synchronized` before JDK 24) and unbounded async fan-out remain risks.

**13. When would you still choose WebFlux?**
Streaming (SSE, WebSockets with many idle connections), end-to-end backpressure, gateways, or an existing reactive codebase. Otherwise MVC + virtual threads is simpler to write, debug and observe.

**14. Filter, interceptor or aspect for request audit logging?**
A filter if you need every request including errors and non-MVC paths, and raw request data. An interceptor if you need the handler method's annotations. An aspect if you need typed arguments and results of business methods. For a regulated audit trail, write it transactionally with the business change rather than as a side effect.

**15. How is a JWT validated in a Spring resource server, and where do you put "user can only see their own orders"?**
`BearerTokenAuthenticationFilter` extracts the token and `JwtDecoder` validates the signature against the issuer's JWKS (cached by `kid`) plus `exp`/`nbf`, `iss` and `aud`. No call to the authorization server per request. Scopes become authorities for URL rules. Ownership needs request data, so it goes in method security (`@PreAuthorize("@accountAccess.owns(authentication, #request.accountId())")`), and the query is also scoped by account.

**16. Why disable CSRF for your API, and when must you not?**
CSRF abuses cookies that browsers attach automatically. A stateless API using bearer tokens in a header is not vulnerable. If authentication relies on cookies (session or a token in a cookie), CSRF must stay enabled.

**17. Your `@Scheduled` job runs on 6 pods. What happens and how do you fix it?**
It runs 6 times. Use ShedLock (a lock row with `lockAtMostFor`/`lockAtLeastFor` and the DB clock), a clustered Quartz, or move the job to a Kubernetes CronJob or EventBridge Scheduler. Also make the job idempotent.

**18. How do you keep a Spring Boot test suite fast?**
Mostly unit tests and slices; few `@SpringBootTest`s with one shared configuration so the context cache is reused (identical `@MockitoBean` sets, profiles and properties); containers as beans or singletons; no `@DirtiesContext`; background jobs off; and Testcontainers with the real database instead of H2 mocks that hide bugs.

**19. What replaced `@MockBean`, and what is different?**
`@MockitoBean` and `@MockitoSpyBean` from Spring Framework 6.2 (Boot 3.4). `@MockBean` was deprecated in 3.4 and removed in Boot 4. The new annotations work on test fields but not inside `@Configuration` classes, and they are part of the context cache key like before.

**20. How do you size JVM memory for a container and make startup faster?**
Heap as a percentage (`MaxRAMPercentage` around 75), leaving room for metaspace, threads, direct buffers and GC; memory request equal to limit; verify with NMT; exit on OOM. For startup: CDS (or the AOT cache on Java 25), the extracted jar layout and avoiding heavy init work. Native image only where cold start dominates (scale-to-zero, Lambda), accepting the build and compatibility costs and lower peak throughput.

---

## 15. Explain it in 60 seconds

"Spring Boot is the Spring container plus conditional auto-configuration. At startup it registers bean definitions from my code, then, deferred, the auto-configurations listed in `AutoConfiguration.imports` whose conditions match. Because they run after my configuration and use `@ConditionalOnMissingBean`, my beans always win, and when something surprises me I read the conditions report.

Most cross-cutting features are proxies created by bean post-processors: transactions, caching, async, method security, retries. So they only apply to calls that go through the proxy, and calling a method on `this` silently skips them. I keep transactions short in the application layer, never wrap remote calls in them, and publish events after commit, or through an outbox when an event must not be lost.

For the web tier in 2026, Spring MVC with Java 21 virtual threads handles I/O-bound concurrency with plain imperative code, as long as I treat the connection pool and downstream limits as the real bottleneck and set timeouts, retries and circuit breakers deliberately. Config is validated `@ConfigurationProperties` records, with secrets from AWS. I secure the API as a JWT resource server with deny-by-default rules and method-level ownership checks. I test with slices and Testcontainers via `@ServiceConnection`, keeping the context cache warm. I ship a layered, non-root image sized to the container's memory limit, with graceful shutdown, probes, metrics and traces. And I upgrade one minor at a time, which matters now that Boot 4 is out and 3.5 has left open-source support."
