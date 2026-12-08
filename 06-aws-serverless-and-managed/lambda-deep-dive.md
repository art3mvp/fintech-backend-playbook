# Lambda in depth (for Java developers)

Back to [README](README.md). Numbers below were checked against the AWS Lambda documentation in December 2026.
Limits change (the maximum timeout and the async payload limit both changed recently), so re-check before quoting.

---

## 1. Execution model and lifecycle

An **execution environment** is a Firecracker microVM with your runtime and code. Its lifecycle:

```mermaid
sequenceDiagram
    participant S as Lambda service
    participant E as Execution environment
    participant H as Your handler
    Note over S,E: Cold start: no free environment
    S->>E: INIT: start runtime (JVM), load extensions
    E->>H: static init + constructor (SDK clients, ObjectMapper)
    S->>H: INVOKE #1 (event, context)
    H-->>S: response
    Note over E: frozen between invocations: no CPU for background threads
    S->>H: INVOKE #2 (warm: same JVM, same objects)
    H-->>S: response
    Note over S,E: idle for a while or platform recycling
    S->>E: SHUTDOWN (extensions get a short notice)
```

What follows from it:

- **One invocation per environment at a time** (on-demand functions). Concurrency is the number of environments busy right now. There is no shared thread pool across requests as in Tomcat.
- **Reuse is the optimisation.** Create SDK clients, `ObjectMapper`, compiled regexes and configuration once (static fields or constructor). The second invocation in the same environment gets them for free.
- **The environment is frozen between invocations.** Background threads (schedulers, Kafka heartbeat threads, async log appenders) do not get CPU while frozen. Flush logs and finish work before returning.
- **Environments are disposable.** Lambda recycles them at any time; never rely on local state (`/tmp`, in-memory caches) beyond "nice to have".
- **Billing:** requests + duration (milliseconds) x configured memory. Since August 2025 the INIT phase is billed for on-demand functions on managed runtimes too, so a slow cold start now costs money as well as latency.

### Memory and CPU

- Memory from **128 MB to 10,240 MB** in 1 MB steps. CPU is allocated proportionally; at about **1,769 MB** a function has the equivalent of one vCPU.
- For Java, more memory usually means faster INIT (class loading, JIT) and faster handlers, so **the cheapest setting is often not the smallest one**. Measure with AWS Lambda Power Tuning (open-source Step Functions tool) instead of guessing.
- Graviton (`arm64`) is usually cheaper per GB-second; check native dependencies.

### Timeouts

- On-demand functions: up to **30 minutes** per invocation (raised from 15 minutes in November 2026). Lambda Managed Instances allow longer for async/ESM invocations. Check the docs for your invocation type.
- In practice the **caller's timeout wins**: API Gateway REST APIs default to 29 seconds (raisable for regional/private REST APIs, possibly at the cost of throttle quota), ALB and clients have their own. A 10-minute synchronous API is a design smell; use async (202 + status endpoint, or Step Functions).
- Set the function timeout slightly above the realistic p99.9 of the work, not at the maximum: a hung call to a dead dependency should fail fast and be retried, not burn 30 minutes of duration.

### Other quotas worth knowing (per function unless stated)

| Item | Value (Dec 2026) |
|---|---|
| Account concurrency per region | 1,000 by default, raisable to tens of thousands |
| Scaling rate | 1,000 new execution environments every 10 seconds, per function |
| Request rate | 10 x the concurrency quota (each environment up to 10 RPS) |
| Sync payload | 6 MB request / 6 MB response (200 MB for streamed responses) |
| Async payload | 1 MB |
| Environment variables | 4 KB total |
| Layers | 5 |
| Zip package | 50 MB zipped (direct upload), 250 MB unzipped including layers |
| Container image | 10 GB uncompressed |
| `/tmp` | 512 MB to 10,240 MB |
| Network bandwidth per environment | 625 Mbps |

New accounts can start with lower concurrency and memory quotas that AWS raises with usage.

---

## 2. Cold starts and Java mitigations

A cold start is INIT on a new environment. It happens on the first request, on every scale-out, after deployments and when Lambda recycles environments. For Java the cost is JVM start, class loading and framework wiring; a plain handler with the AWS SDK can be a few hundred milliseconds, a full Spring Boot context several seconds. Measure your own (`Init Duration` in the REPORT log line).

| Mitigation | How it works | Cost | Trade-offs |
|---|---|---|---|
| **Lean code** | Fewer dependencies, no classpath scanning, URL-connection HTTP client in the SDK, avoid reflection-heavy DI | Free | Less framework convenience |
| **SnapStart** | On publish, Lambda runs INIT, snapshots memory + disk of the environment, and restores new environments from the snapshot | No extra charge for Java (other runtimes pay caching + restore) | Published versions/aliases only; not with provisioned concurrency, EFS, or ephemeral storage > 512 MB; uniqueness/connection pitfalls (below) |
| **Priming (with SnapStart)** | In a CRaC `beforeCheckpoint` hook, execute the hot code paths (serialisation, SDK marshalling, even a dummy DB call) so they are loaded and JIT-compiled in the snapshot | Free, a bit of code | Do not prime anything that creates unique or time-sensitive state |
| **Provisioned concurrency** | N environments are kept initialised all the time; requests up to N never see INIT | Billed per hour for the provisioned amount + lower duration price | You pay for idle; can be auto scaled on a schedule (market hours) |
| **More memory** | More CPU during INIT | Higher GB-s price, often offset by shorter duration | Measure |
| **GraalVM native image** | Ahead-of-time compiled binary on a custom runtime (`provided.al2023`) | Free at runtime | Long builds, reflection/resource configuration, no JIT peak performance, harder debugging |
| **Tiered compilation flag** | `-XX:TieredStopAtLevel=1` via `JAVA_TOOL_OPTIONS` favours C1 for short-lived functions | Free | Lower peak throughput for long-running invocations |

### SnapStart pitfalls (the interview favourite)

The snapshot is taken once and restored into many environments, so anything computed during INIT is **shared**:

- **Uniqueness:** a `UUID`, `SecureRandom` seed or a "node id" created in INIT is identical in every restored environment. Generate them in the handler or re-seed in `afterRestore`. AWS documents which built-in randomness sources are snapshot-safe on its Java runtimes; anything else (your own PRNG state, IDs cached in fields) is not.
- **Network connections:** connections opened during INIT may be dead after restore. The AWS SDK reconnects transparently; JDBC pools and custom sockets need validation on borrow or re-creation in `afterRestore`.
- **Temporary data:** credentials, tokens, cached config with expiry, "start time" timestamps must be refreshed.

See [`GetQuoteHandler.java`](snippets/lambda/src/main/java/com/acme/invest/pricing/lambda/GetQuoteHandler.java) for a handler that registers a CRaC `Resource` and primes in `beforeCheckpoint`.

### Running Spring Boot on Lambda

| Approach | What you write | Good for |
|---|---|---|
| **Plain handler** (`RequestHandler<I,O>`) | No framework, constructor wiring by hand | Small focused functions: the default for consumers |
| **Spring Cloud Function** + AWS adapter | `@Bean Function<FillExecuted, Result>`; the adapter's `FunctionInvoker` is the handler | Teams who want Spring DI/config but function-shaped code |
| **AWS Serverless Java Container** | Wraps an existing Spring MVC app; API Gateway events become servlet requests | Lifting existing REST controllers |
| **AWS Lambda Web Adapter** | Run the unchanged Spring Boot jar (embedded server); the adapter (extension) translates events to HTTP | Same image runs on Lambda and on ECS |

All of them still start a Spring context, so pair them with SnapStart and keep the context small (no unused auto-configuration, lazy init where safe). Spring Cloud Function example:

```java
@SpringBootApplication
public class NotificationFunctions {

    // Handler: org.springframework.cloud.function.adapter.aws.FunctionInvoker::handleRequest
    // Env: SPRING_CLOUD_FUNCTION_DEFINITION=notifyLargeTrade
    @Bean
    public Function<LargeTradeFilled, NotificationResult> notifyLargeTrade(PushGateway push) {
        return event -> push.send(event.accountId(),
                "Your order %s was filled for %s %s".formatted(
                        event.orderId(), event.notional().amount().toPlainString(), event.notional().currency()));
    }
}
```

**Newer form factors to be aware of (check their status for Java before proposing them):** *Lambda Managed Instances* run functions on EC2 instances in your account managed by Lambda, with several concurrent requests per environment and EC2-based pricing (useful for steady high-volume functions). *Lambda Web Functions* (October 2026) run a standard HTTP server with many concurrent requests per environment, but launched with Node.js only. *Lambda durable functions* checkpoint multi-step code and can wait for long periods without compute charges; the Java SDK started as a developer preview.

---

## 3. Concurrency and throttling

```
concurrency ≈ requests per second × average duration (s)
e.g. 400 fills/s × 0.05 s = 20 concurrent environments
```

- **Account quota:** 1,000 concurrent executions per region by default (raisable). Lambda always keeps 100 unreserved for functions without reservations.
- **Scaling rate:** each function can add 1,000 execution environments every 10 seconds. A market-open spike beyond that gets throttled while it scales.
- **Reserved concurrency** on a function = guaranteed share **and** hard cap. Use it to protect a downstream (Aurora connections, a partner API) and to stop one noisy function starving others. Setting it to 0 is an emergency "off switch".
- **Provisioned concurrency** = warm floor (cost). It counts against reserved/account concurrency.
- **ESM maximum concurrency** (SQS): caps how many concurrent invocations one queue mapping drives, without the side effects of reserved concurrency on other triggers. Prefer it to reserved concurrency for queue consumers.

What happens when throttled depends on the invocation type:

| Invocation | Examples | On throttle / error |
|---|---|---|
| **Synchronous** | API Gateway, ALB, SDK `Invoke`, Step Functions task | Caller gets the error (429 for throttle) and decides to retry |
| **Asynchronous** | S3 notifications, SNS, EventBridge, `InvocationType=Event` | Lambda queues internally, retries (two retries by default; configurable), then sends to DLQ / on-failure destination |
| **Event source mapping (poll-based)** | SQS, Kinesis, DynamoDB Streams, MSK, MQ | Lambda's poller retries; for SQS messages return to the queue after visibility timeout; for streams the shard is blocked until success/expiry |

---

## 4. Event source mappings in detail

### SQS

```mermaid
sequenceDiagram
    participant Q as SQS queue
    participant P as Lambda poller (ESM)
    participant F as Function
    participant D as DLQ
    P->>Q: ReceiveMessage (long poll, batch)
    Q-->>P: m1, m2, m3 (now invisible for VisibilityTimeout)
    P->>F: invoke {Records:[m1,m2,m3]}
    F-->>P: {batchItemFailures:[{itemIdentifier:m2}]}
    P->>Q: DeleteMessage m1, m3
    Note over Q: m2 becomes visible again after VisibilityTimeout
    Q->>D: after maxReceiveCount receives, redrive policy moves m2
```

Settings that matter (values checked December 2026):

- **Batch size:** up to 10,000 for standard queues, 10 for FIFO (more in provisioned mode). Above 10 you must set a **batching window** (0 to 300 seconds). The 6 MB invoke payload can cap the batch earlier.
- **Visibility timeout ≥ 6 x function timeout** (+ batching window). Too short and messages reappear while still being processed.
- **Redrive policy** on the source queue with `maxReceiveCount` of at least 5, so that throttling-related receives do not send healthy messages to the DLQ.
- **`ReportBatchItemFailures`** in `FunctionResponseTypes`. Without it, the returned list is ignored and any exception fails the whole batch.
- **Scaling:** standard (non-provisioned) mode starts with a handful of concurrent invocations and adds up to 300 per minute, to a maximum of 1,250 concurrent invocations per mapping. **Provisioned mode** allocates dedicated pollers (configurable min/max) for faster, predictable scaling at extra cost.
- **Maximum concurrency** on the mapping to protect downstreams (not combinable with provisioned mode).
- **Message size:** SQS now allows up to 1 MiB per message; for bigger payloads use the claim-check pattern (S3 object + pointer).

Partial batch response rules (from the docs):

- Empty or null `batchItemFailures` = full success.
- An exception, invalid JSON, or an `itemIdentifier` that is null/empty/unknown = **whole batch failed**.
- FIFO: stop at the first failure and return the failed **and all unprocessed** message IDs, otherwise ordering within a group breaks.
- When the function returns a response (even with failures) Lambda does not back off; when it throws, Lambda backs off. Persistent downstream outages therefore look better with an exception (back-off) than with "all failed" responses.

Two ways to implement it in Java: hand-rolled, as in [`FillEventsSqsHandler.java`](snippets/lambda/src/main/java/com/acme/invest/portfolio/lambda/FillEventsSqsHandler.java), or Powertools' batch module:

```java
public class FillBatchHandler implements RequestHandler<SQSEvent, SQSBatchResponse> {
    private final BatchMessageHandler<SQSEvent, SQSBatchResponse> handler =
            new BatchMessageHandlerBuilder()
                    .withSqsBatchHandler()
                    .buildWithMessageHandler(this::apply, FillExecuted.class); // deserialises the body for you

    @Override
    public SQSBatchResponse handleRequest(SQSEvent event, Context context) {
        return handler.processBatch(event, context); // processBatchInParallel(...) exists, but not for FIFO
    }

    private void apply(FillExecuted fill, Context context) { /* throw to mark this message failed */ }
}
```

### Kinesis and DynamoDB Streams

Stream records are ordered per shard (Kinesis) or per item (DynamoDB Streams), so the mapping processes each shard in order and a failure **blocks the shard**. DynamoDB Streams keep records for 24 hours; Kinesis retention is configurable from 24 hours up to 365 days. Configure:

- `BisectBatchOnFunctionError`: split a failing batch to isolate the poison record.
- `MaximumRetryAttempts` and `MaximumRecordAgeInSeconds`: stop retrying eventually.
- **On-failure destination** (SQS, SNS, S3): receives metadata about the discarded records so they can be investigated and replayed.
- **Partial batch response**: for streams, `itemIdentifier` is the record's **sequence number**; Lambda checkpoints at the lowest failed sequence number and retries from there.
- `ParallelizationFactor` (1 to 10): multiple concurrent batches per shard while keeping per-key order.
- `StartingPosition: TRIM_HORIZON` for DynamoDB Streams (with `LATEST`, events can be missed while the mapping is created).
- At most two Lambda consumers per DynamoDB stream shard for single-region tables (one for global tables); if more consumers need the changes, fan out through EventBridge Pipes -> bus.

### MSK / self-managed Kafka

The ESM acts as a consumer group (group id configurable), polls partitions and invokes with batches grouped by partition, preserving order per partition. Offsets are committed after successful invocation, so processing is at-least-once. Supports filtering, on-failure destinations and provisioned mode for throughput. It is a good fit for lightweight consumers of `executions.v1` (notifications); heavy, stateful consumers stay on ECS.

### Event filtering

Every ESM can filter with EventBridge-style patterns before invoking (you are not billed for filtered-out records). For SQS, filtered-out messages are **deleted**, so do not filter a queue that has other intended consumers.

---

## 5. Asynchronous invocation, DLQs and destinations

- Async invocations go to an internal queue; Lambda retries failures (by default, two retries) with backoff, and drops events older than the configured **maximum event age**.
- **DLQ** (function-level, SQS or SNS standard): receives the original event plus `RequestID`, `ErrorCode`, `ErrorMessage`.
- **Destinations** (function, version or alias level): on-success and on-failure targets: SQS, SNS, Lambda, EventBridge, and S3 for failures. The record includes request and response context. Prefer destinations for new designs.
- **For SQS-triggered functions** none of that applies: the DLQ is the **source queue's redrive policy**. For streams, use the ESM on-failure destination.

---

## 6. VPC access

- Attach a function to a VPC only when it must reach private resources (Aurora, ElastiCache, internal ALBs, MSK).
- Lambda creates shared **Hyperplane ENIs** per subnet + security group combination, so the old per-environment ENI cold-start penalty is gone, but function creation/updates in a VPC take longer and ENIs count against VPC quotas.
- A VPC-attached function has **no internet and no public AWS endpoint access** unless you add NAT (cost per GB) or **VPC endpoints** (gateway endpoints for DynamoDB/S3, interface endpoints for SQS, Secrets Manager, KMS, etc.).
- Relational DBs: many short-lived environments each opening connections will exhaust Aurora connections; use **RDS Proxy** (pooling, IAM auth) or the **RDS Data API** (HTTP) where supported. Better: question whether that workload belongs on Lambda.

---

## 7. Layers, packaging, extensions

- **Layers** (up to 5) share libraries or binaries across functions. For Java they are less useful than in Python/Node: the shaded jar already contains dependencies, and layers complicate versioning. Common use: the Lambda Web Adapter, observability agents.
- **Extensions** run alongside the function inside the environment (telemetry, secrets caching). They add to INIT time and can delay the next batch for ESMs.
- **Container images** (up to 10 GB) when you need native libs or the same base image as ECS; SnapStart supports container images with runtime hooks configured.

---

## 8. Idempotency with Powertools for AWS Lambda (Java)

How `@Idempotent` works:

1. Compute a hash of the idempotency key (whole payload, a JMESPath subset via `withEventKeyJMESPath`, or a parameter marked `@IdempotencyKey`).
2. Conditional `PutItem` of a record `{id, status: INPROGRESS, expiration}` into a DynamoDB table (partition key `id`, TTL attribute `expiration`).
3. If the put succeeds: run the method, then update the record to `COMPLETED` with the serialised result.
4. If a record exists and is `COMPLETED`: return the stored result without running the method. If `INPROGRESS`: throw an "already in progress" error (a concurrent duplicate), which should be retried later.
5. Optional `withPayloadValidationJMESPath`: detect the same key with a different payload (a client bug, or tampering) and fail loudly.

Important details:

- Call `Idempotency.registerLambdaContext(context)` when the annotated method is not the handler, so an INPROGRESS record does not outlive the invocation timeout.
- **Expiration** (default one hour) must cover the longest redelivery you allow (DLQ redrive, EventBridge archive replay). Otherwise a redriven message runs again.
- **The window:** if the function dies after the side effect but before the record becomes COMPLETED, a retry after the INPROGRESS record expires runs the side effect again. For positions and cash, make the effect itself conditional, as [`DynamoDbPositionUpdater`](snippets/lambda/src/main/java/com/acme/invest/portfolio/lambda/DynamoDbPositionUpdater.java) does with a marker item in the same `TransactWriteItems`.
- `@Idempotent` relies on AspectJ compile-time weaving; see the [`pom.xml`](snippets/lambda/pom.xml).

---

## 9. Observability for Lambda (short)

- Structured JSON logs (Powertools Logging or Lambda's native JSON log format) with `orderId`, `fillId`, `accountId` as fields; set log retention.
- Metrics: `Errors`, `Throttles`, `Duration` p99, `ConcurrentExecutions`, `IteratorAge` (streams), `ApproximateAgeOfOldestMessage` (SQS), DLQ depth.
- Tracing: X-Ray or OpenTelemetry (ADOT) to follow an order across API Gateway -> Lambda -> EventBridge -> SQS -> Lambda.
