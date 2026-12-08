# Consuming APIs well

> Code: [`HttpClientsConfig`](snippets/order-service/src/main/java/com/acme/invest/order/client/HttpClientsConfig.java),
> [`PricingClient`](snippets/order-service/src/main/java/com/acme/invest/order/client/PricingClient.java),
> [`QuoteApi`](snippets/order-service/src/main/java/com/acme/invest/order/client/QuoteApi.java),
> [`ExecutionClient`](snippets/order-service/src/main/java/com/acme/invest/order/client/ExecutionClient.java),
> breaker config in [`application.yml`](snippets/order-service/src/main/resources/application.yml).

Half of "working with APIs" is being a good client. Most cascading outages are caused by callers: no timeouts, aggressive
retries, no isolation.

## 1. Timeouts

| Timeout | Protects against | Typical starting point |
|---|---|---|
| Connection pool acquisition | All connections busy: waiting forever for a slot | Short (tens to hundreds of ms) |
| Connect (TCP + TLS) | Host unreachable, SYN dropped | 100-500 ms inside a region |
| Read / response | Server accepted the request and hangs | From the dependency's latency SLO, e.g. p99.9 x 1.5 |
| Overall deadline per user request | The sum of retries and hops exceeding what the user will wait | From the product requirement, e.g. 2 s for "place order" |

Rules:
- **Every** client gets explicit values. Defaults are often infinite or very long (the JDK `HttpClient` has no request
  timeout by default; check the defaults of whatever request factory you use).
- Set them **per dependency** (one RestClient per downstream), not one global value.
- Budget: `attempts x read timeout + backoff` must fit inside the caller's deadline, and the deadline must be shorter
  than the timeout of whoever calls you (the gateway, the app). Otherwise you keep working on requests whose caller
  already gave up.
- Propagating the remaining deadline downstream (as gRPC does natively) is the advanced version; in HTTP you do it with a
  custom header or simply by sizing timeouts consistently.

## 2. Retries

Retry only when **all** are true:
1. The failure is **transient**: connect errors, timeouts, connection resets, 502/503/504, 429 (after Retry-After).
   Never other 4xx: the same request will get the same answer. Usually not 500 either (often a deterministic bug), unless
   the provider documents otherwise.
2. The operation is **idempotent** (GET/PUT/DELETE) or made idempotent with an **Idempotency-Key** (POST). A read timeout
   on a non-idempotent POST means "unknown outcome"; retrying without a key risks a double execution.
3. There is **budget** left in the deadline.

Keep retries **few** (1-2 extra attempts) and **at one layer only**. If the mobile app, the gateway, the BFF, the service
and a sidecar each retry 3 times, one failing call becomes 3^5 = 243 calls on the struggling dependency. Pick the layer that
has the context (usually the immediate caller) and disable the others or make them retry-aware. Retry budgets (e.g. retries
may add at most 10 % extra traffic) cap amplification globally.

Honour `Retry-After` on 429/503: waiting less than the server asked is how you get blocked.

### Backoff and jitter

```
sleep = random_between(0, min(cap, base * 2^attempt))        # "full jitter"
sleep = base * 2^attempt * (1 +/- randomizationFactor)       # Resilience4j ofExponentialRandomBackoff
```

Exponential backoff spreads retries over time; **jitter** de-synchronizes clients. Without jitter, 500 instances that failed
at the same moment retry at the same moment, again and again (thundering herd), and the dependency never recovers. The
snippet uses `IntervalFunction.ofExponentialRandomBackoff(100 ms, 2.0, 0.5)`: roughly 100 ms then 200 ms, each +/- 50 %.

## 3. Circuit breaker

```mermaid
stateDiagram-v2
  [*] --> Closed
  Closed --> Open: failure rate or slow-call rate >= threshold (after minimum calls)
  Open --> HalfOpen: wait duration elapsed
  HalfOpen --> Closed: trial calls succeed
  HalfOpen --> Open: trial calls fail
```

- **Closed**: calls pass, outcomes recorded in a sliding window (count- or time-based).
- **Open**: calls fail immediately with `CallNotPermittedException`. Protects the dependency (lets it recover) and the
  caller (no threads/connections stuck waiting on timeouts).
- **Half-open**: a few trial calls decide whether to close again.
- Count as failures: I/O errors, timeouts, 5xx, and **slow calls** (slow-call threshold), because a dependency that answers
  in 10 s is effectively down. Do **not** count 4xx: they are the caller's fault, not a health signal
  (`ignore-exceptions` in the config).
- One breaker per dependency (or per dependency + critical operation). Do not wire the breaker state into your own
  readiness probe: an open breaker to `pricing-service` would make Kubernetes restart healthy `order-service` pods.
- Composition: **Retry outside, CircuitBreaker inside** (each attempt is recorded; an open breaker is not retried). That is
  Resilience4j's default aspect order when using annotations (Retry is the outermost). The snippet composes it explicitly.
- **Fallbacks** must be honest. For pricing in an order flow, a cached price from 5 minutes ago is not acceptable for buying
  power checks of a MARKET order: fail with 503 and Retry-After. For a portfolio valuation screen, a stale price clearly
  labeled with its timestamp is fine. Fallback policy is a product decision.

Related tools: **bulkhead** (limit concurrent calls to one dependency so it cannot consume all threads/connections; with
virtual threads, a semaphore bulkhead is the relevant one), **rate limiter** on the client (respect the provider's quota),
**time limiter** (async timeouts).

## 4. Idempotency on the client side

- Generate the Idempotency-Key once per logical operation, store it with the pending action, reuse it on every retry,
  including after a restart. A key generated inside the retry loop is useless.
- In event-driven flows derive it from business ids: `"route-" + orderId`. A Kafka consumer re-processing the same message
  after a rebalance sends the same key, and the downstream deduplicates.
- With a key, retry on timeouts and 5xx, and on **409 "in progress"** (same key, later).
- On 422 "key reused", do not retry: it is a bug in key generation.
- Log the key with the request; it is the best correlation handle when reconciling with the provider.

## 5. Spring's HTTP clients (Spring Framework 6/7, Boot 3/4)

| Client | Since | Style | Use when | Notes |
|---|---|---|---|---|
| `RestTemplate` | 3.0 | Synchronous, template methods | Existing code only | Deprecated as of Spring Framework 7.0; migrate to RestClient |
| `WebClient` | 5.0 | Reactive (`Mono`/`Flux`), non-blocking | Reactive stacks (WebFlux), streaming, very high fan-out without virtual threads | Pulls in Reactor; calling `.block()` everywhere in MVC apps gives you the cost without the benefit |
| `RestClient` | 6.1 | Synchronous, fluent | **Default for new code** in Spring MVC services | Shares infrastructure with RestTemplate (message converters, interceptors, request factories); with virtual threads, blocking is cheap |
| HTTP interfaces (`@HttpExchange`, `@GetExchange`...) | 6.0 | Declarative Java interface, proxy generated by `HttpServiceProxyFactory` | Many endpoints of one API, readable client code | Backed by RestClient, WebClient or RestTemplate adapters. Spring Framework 7 adds HTTP service groups (`@ImportHttpServices`) to register them as beans with shared configuration |

Practical points:
- Inject the auto-configured `RestClient.Builder` instead of `RestClient.create()`: Boot applies message converters,
  customizers and **observability** (metrics/traces for client requests) to builder-created clients.
- Timeouts: configure the request factory (as in the snippet, `JdkClientHttpRequestFactory` with a connect timeout on the
  `HttpClient` and `setReadTimeout`). Recent Boot versions also expose HTTP client settings through properties and a
  request-factory builder; check the reference documentation of your Boot version for the exact names.
- Error handling: `retrieve()` throws `HttpClientErrorException` / `HttpServerErrorException` subclasses (e.g.
  `HttpClientErrorException.NotFound`), I/O problems become `ResourceAccessException`. Translate them into your own
  domain exceptions at the client boundary (`PricingUnavailableException`) so the rest of the code does not depend on
  HTTP library types. `onStatus(...)` or `defaultStatusHandler(...)` let you parse the provider's Problem Details.
- Service-to-service auth: Spring Security 6.4+ provides `OAuth2ClientHttpRequestInterceptor` to attach client-credentials
  tokens to RestClient requests (token caching and refresh handled for you).
- Never forward the end user's `Authorization` header blindly to third parties.

## 6. Handling pagination as a client

- Follow the provider's `next` link or pass back the cursor **verbatim**; never construct or decode cursors.
- Keep filters identical across pages (cursors are usually bound to them).
- Stream pages lazily (the snippet uses `Stream.iterate(firstPage, hasNext, fetchNext)`) so `findFirst()` or `limit()` stop
  fetching early; cap the number of pages as a safety valve against a server bug.
- Handle a cursor expiring mid-iteration (400 invalid cursor): restart, and make your processing idempotent so
  re-processing the first pages is harmless.
- For full synchronizations prefer a change feed (`?updatedSince=` with a cursor, or events) over re-listing everything.
- Offset-paginated providers: expect duplicates/gaps if data changes while you page; deduplicate by id.

## 7. Being a good citizen (and protecting yourself)

- Treat third-party responses as **untrusted input** (OWASP API10:2023): validate schemas, sizes, enum values; tolerate
  unknown fields; do not follow redirects to arbitrary hosts.
- Respect quotas; use client-side rate limiting for bulk jobs.
- Send a meaningful `User-Agent` (service name and version) and a correlation id.
- Contract-test the integration (consumer-driven contracts) and monitor latency/error rates per dependency.

## 8. Interview soundbites

- "Timeouts are mandatory, retries are optional and dangerous."
- "I retry only transient failures, only idempotent operations or ones with an idempotency key, with exponential backoff
  and jitter, at one layer, within the caller's deadline."
- "The breaker ignores 4xx and counts slow calls; retry wraps the breaker, and an open breaker is never retried."
- "RestClient plus virtual threads is my default; WebClient only for a reactive stack or streaming."
