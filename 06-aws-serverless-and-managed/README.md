# 06 - AWS: serverless and managed

> Designing Acme Invest on AWS with both serverless (Lambda, API Gateway, SQS, EventBridge, Step Functions, DynamoDB)
> and managed containers (ECS on Fargate, ALB, Aurora, MSK). Written for a Java backend engineer who has used the big
> clouds but is not an AWS specialist.

## What you must be able to say

1. **Compute is a cost-and-control trade-off.** Lambda when traffic is spiky or event-driven and each unit of work is short; ECS on Fargate for long-lived Spring Boot services with steady traffic, connection pools and Kafka consumers; EKS only if the organisation already runs Kubernetes well.
2. **Every AWS integration is at-least-once.** SQS, EventBridge, SNS, Lambda event source mappings and Step Functions Express can all deliver twice, so every consumer that moves money or positions is idempotent on a **business key**, enforced by a conditional write in the same transaction as the effect.
3. **Failure handling is designed, not defaulted:** partial batch responses, a DLQ with an alarm, retries with backoff and jitter, visibility timeout of at least 6x the function timeout, and a saga with compensations for multi-step workflows.
4. **Security is IAM-first:** one role per workload, least privilege on resource ARNs, resource policies with `aws:SourceArn`, private subnets plus VPC endpoints, KMS encryption at rest, TLS in transit, and a multi-account landing zone.
5. **Reliability is multi-AZ by default and multi-region by decision:** pick backup-restore, pilot light, warm standby or active-active from the RTO/RPO the business signs off, and know your quotas before market open finds them for you.

---

## How this directory is organised

| File | What it covers |
|---|---|
| this `README.md` | Compute decision guide, summaries of every topic, both reference architectures, mistakes, interview Q&A, 60-second script |
| [`lambda-deep-dive.md`](lambda-deep-dive.md) | Execution model, cold starts and Java mitigations, concurrency, event source mappings, partial batch failures, DLQs and destinations, VPC, layers, idempotency |
| [`integration-services.md`](integration-services.md) | API Gateway vs ALB, SQS, SNS, EventBridge (buses, rules, Pipes, Scheduler), Step Functions and sagas, Kinesis vs MSK, the decision table |
| [`managed-building-blocks.md`](managed-building-blocks.md) | ECS/Fargate anatomy and deployments, S3, ElastiCache, Secrets Manager / Parameter Store, KMS, Cognito, CloudFront, Route 53 |
| [`networking-security-reliability.md`](networking-security-reliability.md) | VPC, subnets, security groups, endpoints, IAM policy anatomy, encryption, multi-account, multi-AZ / multi-region, RTO/RPO, quotas, Well-Architected |
| [`iac-delivery-cost.md`](iac-delivery-cost.md) | Terraform vs CDK vs SAM/CloudFormation, environments, CI/CD pipeline shape, what drives the bill |

Snippets (all in the Acme Invest domain):

| Snippet | Shows |
|---|---|
| [`snippets/lambda/.../FillEventsSqsHandler.java`](snippets/lambda/src/main/java/com/acme/invest/portfolio/lambda/FillEventsSqsHandler.java) | Java 21 SQS batch handler: partial batch failure reporting, FIFO-safe early stop, Powertools idempotency keyed by `fillId` |
| [`snippets/lambda/.../DynamoDbPositionUpdater.java`](snippets/lambda/src/main/java/com/acme/invest/portfolio/lambda/DynamoDbPositionUpdater.java) | Position + cash update in one DynamoDB transaction guarded by a conditional "fill marker" |
| [`snippets/lambda/.../GetQuoteHandler.java`](snippets/lambda/src/main/java/com/acme/invest/pricing/lambda/GetQuoteHandler.java) | API Gateway HTTP API (payload 2.0) handler with SnapStart priming hooks |
| [`snippets/lambda/pom.xml`](snippets/lambda/pom.xml) | Dependencies, AspectJ weaving for `@Idempotent`, shaded jar |
| [`snippets/sam/template.yaml`](snippets/sam/template.yaml) | SAM: EventBridge rule -> SQS (+DLQ) -> Lambda -> DynamoDB, HTTP API + JWT authorizer, least-privilege IAM, alarms |
| [`snippets/terraform/ecs-order-service/`](snippets/terraform/ecs-order-service/main.tf) | ECS Fargate task definition, service, ALB target group, security groups, task vs execution role, autoscaling |
| [`snippets/stepfunctions/order-placement-saga.asl.json`](snippets/stepfunctions/order-placement-saga.asl.json) | Order saga with retries, `waitForTaskToken`, and compensations in reverse order |
| [`snippets/eventbridge/`](snippets/eventbridge/order-filled-large-trade.pattern.json) + [`snippets/terraform/eventbridge/main.tf`](snippets/terraform/eventbridge/main.tf) | Event pattern (numeric, anything-but, exists), rule + input transformer, archive, Scheduler with time zone |

The Java compiles against the APIs it uses (checked against stubs plus real Jackson; the Maven build needs network access to resolve the AWS jars). The SAM template passes `cfn-lint`. The Terraform was syntax-checked only; run `terraform validate` against your provider version.

---

## 1. Compute decision guide

### The options in one line each

| Option | What you manage | Billing model | Scaling | Typical latency profile |
|---|---|---|---|---|
| **Lambda (on-demand)** | Code + config | Per request + duration x memory (ms granularity); INIT is billed too | Per request, new execution environments in seconds; scale to zero | Cold start on new environments; one request per environment at a time |
| **Lambda Managed Instances** | Code + capacity provider choice | EC2 instance price + management fee + per request, no duration charge (check pricing page) | Instances managed by Lambda, several concurrent requests per environment | Fewer environment starts because each serves many requests (verify for your runtime); you pay for idle capacity |
| **ECS on Fargate** | Container image, task size, service config | Per vCPU-second and GB-second while tasks run | Service auto scaling on CPU / memory / ALB request count / custom metric; minutes, not seconds | Warm JVM, steady p99; JVM start-up only on scale-out |
| **ECS on EC2** | The above + the instances (AMI, patching, capacity providers) | EC2 instances (Savings Plans / Spot apply) | Two layers: tasks and instances | Same as Fargate; better bin-packing and price at scale |
| **EKS** | Kubernetes control plane add-ons, nodes (or Fargate/Auto Mode), manifests, upgrades | Cluster fee + nodes | HPA/Karpenter etc. | Same as containers |
| **ECS Express Mode** | Image + two roles | Underlying resources only (Fargate, ALB) | Opinionated defaults on ECS | Containers |
| **App Runner** | - | - | - | **Closed to new customers**; AWS points to ECS Express Mode. Do not pick it for a new design. |

### How the costs actually compare

- **Lambda wins when utilisation is low or spiky.** You pay nothing while idle, and nothing to over-provision for market open. A queue consumer that runs a few minutes per hour is far cheaper on Lambda.
- **Containers win when utilisation is high and steady.** A Lambda environment handles one request at a time, so a service doing hundreds of requests per second all day pays duration on every request, including time spent waiting on I/O. A Fargate task with a thread pool or virtual threads overlaps thousands of I/O waits on one vCPU. The crossover point depends on request duration, memory and traffic shape: **model it with real numbers, do not guess.**
- **Hidden Lambda costs:** CloudWatch Logs ingestion (often bigger than compute for chatty functions), provisioned concurrency (billed whether used or not), NAT gateway data processing if the function is in a VPC and calls the internet, and API Gateway per-request charges.
- **Hidden container costs:** idle minimum capacity in every AZ, ALB hours and LCUs, NAT gateways, over-sized tasks because "Java needs memory".

### When a Spring Boot service should NOT be a Lambda

Put it on ECS/Fargate (or keep it there) when any of these hold:

1. **It holds long-lived connections or state**: Kafka consumer groups (rebalances on every scale event), WebSocket/streaming quote feeds, JDBC pools to Aurora (hundreds of environments each opening a pool will exhaust `max_connections`; RDS Proxy mitigates but adds cost and latency).
2. **Steady high throughput**: `order-service` at market hours is busy all the time; per-request billing and one-request-per-environment are the wrong model.
3. **Strict p99 latency on a synchronous path** and you cannot accept occasional cold starts, or you would need so much provisioned concurrency that you are paying for servers anyway.
4. **Heavy start-up**: a full Spring context with JPA, Kafka, Actuator and many beans. SnapStart helps a lot, but if you need SnapStart + priming + tuning just to make it tolerable, you are fighting the platform.
5. **Background work inside the service**: schedulers, outbox relays, caches warmed in memory, in-process circuit breakers that need history. Lambda freezes the environment between invocations, so background threads do not run reliably.
6. **Long or unbounded work**: on-demand Lambda now allows up to 30 minutes per invocation (raised from 15 in November 2026), but a synchronous caller (API Gateway, ALB) will time out much earlier.

Lambda is a good fit for Acme Invest's **event consumers and glue**: applying fills to positions, sending notifications, reacting to DynamoDB Streams, scheduled jobs, light read APIs (quotes), webhooks from partners.

```mermaid
flowchart TD
    A[New workload] --> B{Triggered by events or requests<br/>with idle periods?}
    B -- yes --> C{Each unit of work short<br/>and stateless?}
    C -- yes --> D{Needs long-lived connections:<br/>Kafka group, JDBC pool, WebSocket?}
    D -- no --> L[Lambda<br/>+ SnapStart for Java]
    D -- yes --> F
    C -- no --> SF{Multi-step with waits?}
    SF -- yes --> STEP[Step Functions<br/>orchestrating Lambdas/containers]
    SF -- no --> F
    B -- no, steady traffic --> F{Team runs Kubernetes<br/>well already?}
    F -- no --> ECS[ECS on Fargate<br/>ECS on EC2 when big and steady]
    F -- yes --> EKS[EKS]
```

---

## 2. Lambda in depth (summary)

Full detail in [`lambda-deep-dive.md`](lambda-deep-dive.md). The points interviewers probe:

- **Execution model:** an execution environment (Firecracker microVM) goes through **INIT** (runtime start, static init, your constructor), then **INVOKE** many times, then **SHUTDOWN**. One environment handles **one invocation at a time** (on-demand). Anything you create in the constructor or static fields (SDK clients, `ObjectMapper`) is reused across invocations; anything created in the handler is paid for every time.
- **Cold start = INIT on a new environment.** For Java it is dominated by class loading and framework start-up. Mitigations in order of effort: trim dependencies and avoid reflection-heavy frameworks; **SnapStart** (snapshot after INIT, restore on scale-out; no extra cost for Java; works only on published versions/aliases; not combinable with provisioned concurrency, EFS, or ephemeral storage above 512 MB); priming in a `beforeCheckpoint` hook; **provisioned concurrency** (pre-initialised, billed continuously); **GraalVM native image** on a custom runtime (fastest start, slowest build, reflection config pain).
- **Spring Boot on Lambda:** Spring Cloud Function's AWS adapter (function beans), AWS Serverless Java Container (wraps a Spring MVC app), or **AWS Lambda Web Adapter** (runs the HTTP server unchanged and translates events). All work; all carry the full Spring start-up, so pair with SnapStart.
- **Concurrency:** concurrency = requests per second x average duration. Default account quota is 1,000 concurrent executions per region (raisable). Each function can scale by 1,000 execution environments every 10 seconds. **Reserved concurrency** caps and guarantees a function's share; **provisioned concurrency** keeps environments warm. Throttled sync calls get HTTP 429; async and event-source calls are retried by Lambda.
- **Memory = CPU.** 128 MB to 10,240 MB; around 1,769 MB equals one vCPU. Java functions are often cheaper at higher memory because they finish faster.
- **Timeouts:** up to 30 minutes for on-demand functions (check current docs). Keep them short for anything synchronous; the caller's timeout is what matters.
- **Event source mappings (ESM)** poll SQS, Kinesis, DynamoDB Streams, MSK / self-managed Kafka, MQ, DocumentDB and invoke the function with batches. **Partial batch response** (`ReportBatchItemFailures`) returns only the failed records. For streams, failure blocks the shard until it succeeds or expires, unless you use bisect, max retry attempts, max record age and an on-failure destination.
- **DLQ vs destinations:** a DLQ (SQS/SNS) on the function catches failed **async** invocations; **destinations** (SQS, SNS, Lambda, EventBridge, and S3 on failure) carry richer records and support on-success too. For SQS-triggered functions the DLQ belongs on the **source queue** (redrive policy), not the function.
- **VPC:** attach only when you must reach private resources (Aurora, ElastiCache). Lambda uses shared Hyperplane ENIs, so VPC no longer means a big cold-start penalty, but you now need NAT or **VPC endpoints** for AWS APIs and the internet.
- **Idempotency:** use Powertools for AWS Lambda (Java) `@Idempotent` keyed on a business id, and for money a conditional write in the same transaction as the effect (see the snippets).

---

## 3. Integration services (summary)

Full detail and the decision table in [`integration-services.md`](integration-services.md).

| Need | Use | Why not the others |
|---|---|---|
| Public REST API in front of Lambda, needs WAF, API keys/usage plans, request validation, private endpoint, caching | **API Gateway REST API** | HTTP API lacks these features |
| Simple, cheaper JWT-protected API in front of Lambda | **API Gateway HTTP API** | REST costs more for features you do not use |
| HTTP in front of long-running containers, high steady RPS | **ALB** | API Gateway per-request pricing and integration timeout |
| Work queue, one consumer group, buffering and back-pressure | **SQS standard** | - |
| Strict order per key (per account) and dedup | **SQS FIFO** with `MessageGroupId = accountId` | Throughput per group is serial by design |
| Fan-out one message to many queues, push to mobile/SMS/email | **SNS** (+SQS subscriptions) | EventBridge has richer filtering but fewer push protocols |
| Domain events routed by content to many consumers, cross-account, archive and replay, SaaS sources | **EventBridge bus + rules** | - |
| Point-to-point source -> filter -> enrich -> target without glue code | **EventBridge Pipes** | - |
| Cron / one-off schedules with time zones | **EventBridge Scheduler** | - |
| Multi-step workflow with retries, waits, human or callback steps, compensation | **Step Functions Standard** | - |
| High-volume, short, idempotent orchestration | **Step Functions Express** | No callbacks, at-least-once |
| Ordered, replayable stream, multiple independent readers, AWS-native | **Kinesis Data Streams** | - |
| Kafka API, ecosystem (Connect, Streams, schema registry), long retention, existing Kafka skills | **Amazon MSK** | - |

---

## 4. Managed building blocks (summary)

Detail in [`managed-building-blocks.md`](managed-building-blocks.md).

- **ECS service anatomy:** *task definition* (image, CPU/memory, ports, env, secrets, roles, log config) -> *service* (desired count, subnets, security groups, ALB target group, deployment config) -> *auto scaling* (target tracking on CPU or ALB requests per target, scheduled actions for market open). Deploy with rolling + circuit breaker rollback, or ECS **native blue/green** (green revision gets test traffic, then production traffic, bake time with blue kept for instant rollback, Lambda lifecycle hooks for checks).
- **Two IAM roles per task:** the *execution role* (agent pulls image, writes logs, reads secrets for injection) and the *task role* (what the application code can call). Mixing them is a common least-privilege failure.
- **S3** for statements, contract notes, exports (versioning, Object Lock for regulatory retention, lifecycle to cheaper classes, Block Public Access). **ElastiCache** (Valkey/Redis OSS) for quote caches and rate limiting. **Secrets Manager** for rotated credentials, **Parameter Store** for config. **KMS** for envelope encryption with customer-managed keys. **Cognito** user pools for customer login and JWTs. **CloudFront** in front of the web app and cacheable APIs. **Route 53** for DNS, health checks and failover/latency routing.

---

## 5. Networking and security (summary)

Detail in [`networking-security-reliability.md`](networking-security-reliability.md).

- VPC across 3 AZs: **public subnets** (ALB, NAT), **private app subnets** (ECS tasks, VPC-attached Lambdas), **private data subnets** (Aurora, ElastiCache, MSK). Security groups reference each other (ALB SG -> app SG -> DB SG) instead of CIDRs.
- **VPC endpoints**: gateway endpoints for S3 and DynamoDB (no hourly charge), interface endpoints (PrivateLink) for SQS, Secrets Manager, KMS, ECR, CloudWatch Logs, STS. Less NAT cost and traffic never leaves the AWS network.
- **IAM policy anatomy:** `Effect`, `Action`, `Resource`, `Condition`, plus `Principal` in resource policies. Evaluation: explicit deny > explicit allow > implicit deny, intersected with SCPs, permission boundaries and session policies.
- **Encryption:** TLS everywhere in transit (ALB/API Gateway terminate public TLS with ACM certs; enforce TLS to Aurora/MSK); at rest with KMS (DynamoDB, S3, Aurora, SQS, EBS). Customer-managed keys when you need key policies, rotation control and CloudTrail evidence of use.
- **Multi-account:** AWS Organizations + Control Tower landing zone: management, security/audit, log archive, shared networking, and workload accounts per environment (dev, staging, prod). SCPs as guardrails, IAM Identity Center for human access, no long-lived IAM user keys.

---

## 6. Reliability (summary)

- **Multi-AZ is the baseline:** ECS tasks spread over 3 AZs, Aurora with replicas in other AZs, MSK brokers across AZs, DynamoDB/SQS/Lambda are regional (multi-AZ) by design.
- **Multi-region strategies** (cheapest and slowest to most expensive and fastest): **backup and restore** (hours), **pilot light** (data replicated, compute off), **warm standby** (scaled-down full stack running), **multi-site active/active** (both serve traffic; hardest because of data conflicts). Choose from **RTO** (how long can we be down) and **RPO** (how much data can we lose). For a broker, the ledger of orders, fills and cash usually demands RPO near zero, which pushes towards synchronous or strongly consistent replication for that data only.
- **Quotas** (Lambda concurrency, API Gateway throttles, EventBridge PutEvents rate, KMS request rates, ENIs) are part of the design. Check them in Service Quotas, alarm on usage, raise them before launch.
- **Well-Architected pillars:** operational excellence, security, reliability, performance efficiency, cost optimisation, sustainability.

---

## 7. IaC, delivery and cost (summary)

Detail in [`iac-delivery-cost.md`](iac-delivery-cost.md).

- **Terraform** for multi-cloud teams, shared modules, and platform/networking stacks; **CDK** (Java is supported) when developers want real code and constructs; **SAM** for Lambda-centric apps (local invoke, concise event wiring; it is CloudFormation underneath). Mixing is normal: Terraform for the platform, SAM/CDK per service.
- **Environments = accounts**, same code with per-environment parameters, promotion of the **same immutable artifact** (image digest, Lambda version).
- **Pipeline:** build + unit tests -> static analysis and dependency/image scanning -> package (jar, image to ECR) -> IaC plan with policy checks -> deploy to dev -> integration/contract tests -> staging with load test -> manual or automated approval -> prod canary (Lambda alias weights / ECS blue-green) with alarm-based rollback.
- **What drives the bill:** compute hours (idle containers, provisioned concurrency), NAT gateway data processing, data transfer across AZs and out to the internet, CloudWatch Logs ingestion and retention, DynamoDB on-demand at high steady volume, KMS requests, and forgotten non-prod resources.

---

## 8. Reference architectures for Acme Invest

### (a) Serverless: API Gateway -> Lambda -> DynamoDB -> Streams/EventBridge -> consumers

```mermaid
flowchart LR
    subgraph Client
      APP[Mobile / Web app]
    end
    APP -->|HTTPS + JWT| CF[CloudFront]
    CF --> APIGW[API Gateway<br/>REST API + WAF]
    COG[Cognito user pool] -. issues JWT .-> APP
    APIGW -->|JWT authorizer| PLACE[Lambda<br/>place-order]
    APIGW --> QUOTE[Lambda<br/>get-quote]
    PLACE -->|conditional put<br/>orderId| DDB[(DynamoDB<br/>orders, single table)]
    QUOTE --> QDDB[(DynamoDB<br/>quotes)]
    DDB -->|Streams<br/>NEW_AND_OLD_IMAGES| PIPE[EventBridge Pipe<br/>filter + transform]
    PIPE --> BUS{{EventBridge bus<br/>acme-invest-domain-events}}
    BUS -->|OrderPlaced| SFN[Step Functions<br/>order saga]
    SFN --> RES[Lambda<br/>reserve-cash]
    SFN -->|waitForTaskToken| EXQ[[SQS FIFO<br/>execution-requests]]
    EXQ --> EXEC[execution adapter<br/>to venue]
    EXEC -->|FillExecuted| BUS
    BUS -->|FillExecuted rule| PQ[[SQS<br/>portfolio-fill-events]]
    PQ --> FILL[Lambda<br/>apply-fill]
    FILL --> PDDB[(DynamoDB<br/>positions + cash)]
    PQ -. after 5 receives .-> DLQ[[DLQ + alarm]]
    BUS -->|large trade rule| NQ[[SQS<br/>notifications]]
    NQ --> NOTIF[Lambda<br/>notify]
    NOTIF --> SNS[SNS / SES / push]
    BUS --> ARCH[(Archive<br/>for replay)]
```

How it works and why:

- `place-order` validates the request and writes the order with a **conditional put** on `orderId` (client-supplied idempotency key), then returns `202 Accepted`. It does not call other services synchronously.
- **DynamoDB Streams + Pipe** is the transactional outbox for free: the event is derived from the committed write, so there is no dual-write problem. The Pipe filters to the changes we care about and reshapes them into domain events on the bus.
- The **saga** (Step Functions Standard) reserves cash, routes to the market via a FIFO queue grouped by account, waits for the venue ack with a task token, and compensates on failure ([ASL](snippets/stepfunctions/order-placement-saga.asl.json)).
- Fills come back as `FillExecuted` events; the portfolio consumer applies them idempotently ([handler](snippets/lambda/src/main/java/com/acme/invest/portfolio/lambda/FillEventsSqsHandler.java), [SAM](snippets/sam/template.yaml)).
- Every consumer has its **own SQS queue** between the bus and the Lambda: buffering, back-pressure via maximum concurrency, a DLQ per consumer, and redrive.

### (b) Managed containers: ALB -> ECS Fargate Spring Boot services -> Aurora + MSK

```mermaid
flowchart LR
    APP[Mobile / Web app] --> CF[CloudFront + WAF]
    CF --> ALB[Application Load Balancer<br/>public subnets, 3 AZs]
    subgraph VPC private app subnets
      ORD[order-service<br/>ECS Fargate x3+]
      PORT[portfolio-service<br/>ECS Fargate]
      PRICE[pricing-service<br/>ECS Fargate]
      EXEC[execution-service<br/>ECS Fargate]
      NOTIF[notification-service<br/>ECS Fargate]
    end
    ALB -->|/api/v1/orders| ORD
    ALB -->|/api/v1/portfolio| PORT
    ALB -->|/api/v1/quotes| PRICE
    subgraph VPC private data subnets
      AUR[(Aurora PostgreSQL<br/>writer + readers, multi-AZ)]
      MSK{{Amazon MSK<br/>orders.v1, executions.v1,<br/>positions.v1, prices.v1}}
      REDIS[(ElastiCache<br/>quote cache)]
    end
    ORD -->|orders + outbox table| AUR
    ORD -->|outbox relay| MSK
    MSK --> EXEC
    EXEC -->|executions.v1| MSK
    MSK --> PORT
    PORT --> AUR
    PORT -->|positions.v1| MSK
    MSK --> NOTIF
    PRICE --> REDIS
    PRICE -->|prices.v1| MSK
    SM[Secrets Manager] -. DB creds at start .-> ORD
    ECR[ECR] -. images .-> ORD
```

How it works and why:

- Each service is a Spring Boot app in its own ECS service across 3 AZs, behind path-based ALB rules ([Terraform](snippets/terraform/ecs-order-service/main.tf)). Rolling or blue/green deployments with automatic rollback.
- `order-service` writes the order and an **outbox row in the same Aurora transaction**; a relay (Debezium/MSK Connect or a polling publisher) publishes to `orders.v1`. Consumers are Kafka consumer groups with idempotent handling (see the Kafka directory of this playbook).
- Aurora gives relational integrity for the ledger (constraints, transactions across tables, SQL reporting). MSK gives ordered, replayable streams partitioned by `accountId`.

### Honest comparison

| Dimension | (a) Serverless | (b) Containers |
|---|---|---|
| Cost at low/spiky volume | Very low, scales to zero | Pays for minimum tasks, ALB, MSK brokers, Aurora 24/7 |
| Cost at high steady volume | Can exceed containers (per-request + duration + API Gateway) | Predictable, Savings Plans apply |
| Latency | Cold starts on scale-out (mitigated by SnapStart/provisioned concurrency); extra hops (Streams -> Pipe -> bus -> SQS) add end-to-end latency to async flows | Warm JVMs, low steady p99; Kafka end-to-end latency usually lower than multi-hop serverless chains |
| Scaling | Automatic and fast, but bounded by account concurrency and downstream limits | Auto scaling in minutes; pre-scale for market open |
| Data model | DynamoDB: access-pattern-first, single-digit-ms at any scale, but no ad hoc joins; reporting needs exports/streams | Aurora: SQL, joins, constraints, easy reporting; connection limits and vertical write scaling |
| Ordering / replay | Per-item order in Streams (24 h retention), EventBridge archive + replay; ordering across consumers is weaker | Kafka partitions give strong per-key order and long retention with replay by offset |
| Operational burden | No servers, no patching; but many small resources, distributed tracing essential, quotas everywhere | Images to patch, JVM tuning, capacity planning, MSK upgrades; fewer moving parts per flow |
| Local development / testing | Harder (emulators, SAM local, testing in the cloud) | Docker Compose / Testcontainers reproduce almost everything |
| Team skills | New mental model for Spring developers | Natural for a Spring Boot + Kafka team |
| Lock-in | High (event shapes, Step Functions ASL, IAM wiring) | Lower (Spring Boot + Kafka + Postgres run anywhere) |

**What I would actually propose:** a hybrid. The latency-sensitive, steady, stateful core (`order-service`, `execution-service`, Kafka backbone, Aurora ledger) on ECS Fargate + MSK + Aurora; the spiky, event-driven edges (notifications, statement generation, partner webhooks, scheduled jobs, DLQ processors, light read APIs) on Lambda, connected through EventBridge or Kafka-triggered Lambdas. That puts each workload on the model whose cost and failure behaviour fits it.

---

## Common mistakes / red flags

- Deploying a full Spring Boot monolith as one Lambda "because serverless", then fighting cold starts and JDBC connection storms.
- Using the SQS `messageId` as the idempotency key. Duplicates from EventBridge or producers arrive as different messages; use the business id (`fillId`, `orderId`).
- Forgetting `ReportBatchItemFailures` on the event source mapping: the function returns failures, Lambda ignores them, and one poison message makes the whole batch retry forever (until the DLQ).
- Visibility timeout shorter than the function timeout: messages become visible again while still being processed and get processed twice.
- No DLQ, or a DLQ with no alarm and no redrive runbook. A silent DLQ is data loss with extra steps.
- Throwing an exception from a stream (Kinesis/DynamoDB) handler without bisect/max-age/on-failure destination: one bad record blocks the shard for up to the stream retention.
- Putting the Lambda in a VPC "for security" with no endpoints, then paying NAT for every DynamoDB call (or timing out because there is no route).
- Generating random IDs or caching credentials during INIT with SnapStart: every restored environment shares them.
- Execution role and task role merged into one broad role; `Resource: "*"` on DynamoDB/SQS actions.
- Using `double` for prices/amounts anywhere in the pipeline (including Jackson default float parsing).
- Single-AZ anything on the order path; or "multi-region active-active" promised without a plan for write conflicts on balances.
- Assuming AWS limits from memory (they change: Lambda's max timeout and SQS's max message size both changed recently). Check the quota pages.
- Treating Step Functions Express as exactly-once; using Standard for millions of tiny high-rate executions (state transition cost).
- `:latest` image tags in task definitions; unbounded log retention; NAT gateway in every AZ for dev accounts that nobody uses.

---

## Interview questions

1. **When would you run a Spring Boot service on Lambda, and when on ECS Fargate?**
   Lambda for spiky, event-driven, short, stateless work where scale-to-zero pays off (fill consumers, notifications, scheduled jobs). Fargate for steady traffic, long-lived connections (Kafka groups, JDBC pools, WebSockets), strict p99 and background threads. Cost crossover depends on utilisation; I would model it with real traffic.

2. **What is a cold start and how do you reduce it for Java?**
   INIT on a new execution environment: start the runtime, load classes, run static init and the constructor. Reduce it by trimming dependencies and avoiding reflection-heavy frameworks, SnapStart (snapshot after INIT) with priming hooks, more memory (more CPU), provisioned concurrency for a guaranteed floor, or GraalVM native images. SnapStart is the default first move for Java because it is free for Java and needs little code change.

3. **What must you watch out for with SnapStart?**
   State captured in the snapshot is shared by every restored environment: unique IDs, random seeds, temporary credentials, timestamps, open network connections. Generate those after restore or in `afterRestore`. It only works on published versions/aliases, and not with provisioned concurrency, EFS or large ephemeral storage.

4. **Explain Lambda concurrency and throttling.**
   Concurrency is in-flight invocations, roughly RPS x duration. There is a regional account quota (1,000 by default, raisable) and a per-function scaling rate. Reserved concurrency caps a function and guarantees it capacity; provisioned concurrency keeps environments initialised. When throttled, synchronous callers get 429, async invocations and event source mappings are retried by Lambda.

5. **How does SQS -> Lambda handle failures, and what is a partial batch response?**
   The ESM polls, invokes with a batch, and deletes messages on success. If the function throws, the whole batch becomes visible again after the visibility timeout. With `ReportBatchItemFailures` enabled, the function returns the IDs of failed messages and only those are retried. After `maxReceiveCount`, the redrive policy moves them to a DLQ. For FIFO, stop at the first failure and report the rest too, to preserve order.

6. **How do you make an event consumer idempotent on AWS?**
   Pick a business key (`fillId`), not the transport id. Use Powertools `@Idempotent` (DynamoDB-backed record with INPROGRESS/COMPLETED states and TTL) to skip repeated work, and for money-moving effects make the write itself conditional in the same transaction (`attribute_not_exists` on a marker item inside `TransactWriteItems`). Powertools alone has a window if the function dies after the effect but before the record is marked complete.

7. **API Gateway REST API vs HTTP API vs ALB?**
   REST: more features (WAF, API keys and usage plans, request validation, caching, private endpoints, canary, response streaming), higher price. HTTP: cheaper and simpler, JWT authorizers, fewer features. ALB: for containers and high steady RPS, priced per hour plus capacity units rather than per request, also can target Lambda.

8. **SQS standard vs FIFO? How do you keep per-account ordering without killing throughput?**
   Standard: at-least-once, best-effort order, very high throughput. FIFO: ordered within a message group, deduplication, lower throughput per group. Use `MessageGroupId = accountId` so each account is ordered while many accounts process in parallel.

9. **SNS vs EventBridge vs SQS?**
   SQS is a queue for one consumer group. SNS is push fan-out to many subscribers (SQS, Lambda, HTTP, mobile, email) with attribute filtering. EventBridge routes events by content with rich patterns, supports cross-account buses, schema registry, archive and replay, Pipes and Scheduler. For domain events between teams I default to EventBridge with an SQS queue per consumer.

10. **Step Functions Standard vs Express, and how do you implement a saga?**
    Standard: up to one year, exactly-once state transitions, callbacks and `.sync`, priced per transition. Express: up to five minutes, at-least-once (async) or at-most-once (sync), priced per execution/duration, no callbacks. A saga is a sequence of local transactions each with a compensating action; in ASL each step has `Retry` for transient errors and `Catch` routing into compensations executed in reverse order, all idempotent.

11. **Kinesis or MSK?**
    Kinesis: AWS-native, shard-based capacity or on-demand, simple IAM, good Lambda integration, retention up to a year. MSK: Kafka API and ecosystem, partition-level control, consumer groups, Kafka Connect, team skills transfer, more operational knobs. For an existing Kafka-based platform I pick MSK; for an AWS-native ingestion pipeline Kinesis.

12. **Walk me through the IAM roles in an ECS service.**
    Execution role for the ECS agent: pull from ECR, write logs, fetch secrets to inject. Task role for the application's own AWS calls (MSK IAM auth, S3, SQS). Both trust `ecs-tasks.amazonaws.com`, scoped with `aws:SourceAccount`. Least privilege on specific ARNs.

13. **Why VPC endpoints?**
    Private subnets have no internet route; endpoints let workloads reach AWS APIs privately, without NAT data-processing charges, and endpoint policies can restrict which resources are reachable. Gateway endpoints for S3 and DynamoDB, interface endpoints for most other services.

14. **How do you choose a DR strategy?**
    From RTO and RPO agreed with the business per capability. Backup-restore (hours, cheapest), pilot light, warm standby, active-active (minutes/seconds, most expensive and complex). Often different per data: the ledger needs near-zero RPO, the quote cache can be rebuilt.

15. **What drives the AWS bill for a system like this?**
    Always-on compute, NAT gateway processing, cross-AZ and internet data transfer, CloudWatch Logs ingestion, DynamoDB at high steady volume on on-demand mode, provisioned concurrency, idle non-prod environments. Tag everything, use Cost Explorer and budgets per account, and review the top five lines monthly.

16. **Terraform, CDK or SAM?**
    Terraform for platform and multi-cloud with state management and a big module ecosystem; CDK when developers want typed code and higher-level constructs (synthesises CloudFormation); SAM for Lambda-heavy services with concise event wiring and local testing. I would use Terraform for the platform and either SAM or CDK per service, depending on team preference.

17. **How do you deploy safely?**
    Immutable artifacts promoted across environments; Lambda: versions + aliases with weighted canary and CloudWatch alarms for rollback; ECS: blue/green with test traffic, bake time and lifecycle hooks, or rolling with circuit breaker. Database changes are backward compatible (expand/contract) so either version can run.

18. **A queue's DLQ alarm fires at 9:05 on a trading day. What do you do?**
    Check the error in logs/traces for those message IDs, decide if it is poison data or a transient downstream failure. Fix or wait for the dependency, then redrive from the DLQ to the source queue; idempotent consumers make redrive safe. Afterwards, add a test and an alert closer to the cause.

---

## Explain it in 60 seconds

"On AWS I split Acme Invest by workload shape. The steady, latency-sensitive core, order and execution services, runs as Spring Boot on ECS Fargate across three AZs, behind an ALB, with Aurora for the ledger and MSK for ordered event streams. The spiky, event-driven edges run on Lambda: applying fills to positions, notifications, scheduled jobs, light read APIs. For Java on Lambda I keep handlers lean and turn on SnapStart. Everything between services is at-least-once, so every consumer is idempotent on a business key, with a conditional write in the same DynamoDB or database transaction as the effect, partial batch responses, and a DLQ with an alarm and a redrive runbook. Multi-step flows like order placement are a saga in Step Functions with compensations. Security is IAM-first with one role per workload, private subnets with VPC endpoints, and KMS encryption, in a multi-account setup. Multi-AZ is the default; the multi-region strategy comes from the RTO and RPO the business agrees. And I never quote an AWS limit from memory: they change, so I check the quota pages."
