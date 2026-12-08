# Managed building blocks

Back to [README](README.md).

---

## 1. ECS on Fargate: service anatomy

```mermaid
flowchart TB
    subgraph Cluster[ECS cluster: logical grouping, capacity providers]
      subgraph Service[ECS service: order-service]
        T1[Task AZ-a<br/>ENI + SG]
        T2[Task AZ-b<br/>ENI + SG]
        T3[Task AZ-c<br/>ENI + SG]
      end
    end
    TD[Task definition revision N<br/>image digest, cpu/mem, ports,<br/>env, secrets, roles, logs] --> Service
    ALB[ALB listener rule<br/>/api/v1/orders*] --> TG[Target group<br/>type ip, health check /actuator/health/readiness]
    TG --> T1 & T2 & T3
    AS[Application Auto Scaling<br/>target tracking + schedules] --> Service
```

| Piece | What it is | Decisions you make |
|---|---|---|
| **Cluster** | Namespace + capacity providers (Fargate, Fargate Spot, EC2 Auto Scaling groups) | One per environment or per domain; Container Insights on |
| **Task definition** | Immutable, versioned spec (revision) of one or more containers | CPU/memory size, image **by digest**, env vars, secrets from Secrets Manager / Parameter Store, `execution role` vs `task role`, log driver, health check, read-only root filesystem, `stopTimeout` |
| **Task** | A running instance; on Fargate each gets its own ENI in your subnet (`awsvpc`) | Spread across AZs |
| **Service** | Keeps N tasks running, registers them with target groups, does deployments | Desired count, subnets, security groups, health check grace period, deployment strategy, circuit breaker |
| **Auto scaling** | Application Auto Scaling on `DesiredCount` | Target tracking on CPU, memory or `ALBRequestCountPerTarget`; step scaling on custom metrics (consumer lag); scheduled actions for market open/close |

Fargate task sizes range from 0.25 vCPU / 512 MiB up to 32 vCPU / 244 GB (the largest sizes require platform version 1.4.0), with fixed CPU/memory combinations; Linux supports x86_64 and ARM64 (Graviton).

### Spring Boot on Fargate checklist

- `-XX:MaxRAMPercentage=75` (the JVM is container-aware; leave room for metaspace, threads, direct buffers). Do not hard-code `-Xmx` to the task size.
- **Graceful shutdown:** `server.shutdown=graceful`, a shutdown phase timeout shorter than the container `stopTimeout`, and a target group deregistration delay aligned with it. ECS sends SIGTERM, waits `stopTimeout`, then SIGKILL.
- **Readiness vs liveness:** ALB health check on `/actuator/health/readiness` (dependencies ready), container health check (if any) on liveness. Set `health_check_grace_period_seconds` to cover JVM start-up so the ALB does not kill booting tasks.
- **Secrets** injected as env vars from Secrets Manager by the agent at task start (rotation then requires a new deployment), or fetched at runtime by the app (Spring Cloud AWS) to pick up rotations without restart.
- **Logs** to CloudWatch with `awslogs` in non-blocking mode, or FireLens to ship elsewhere; JSON format with trace ids.
- Virtual threads (Java 21) help I/O-heavy services serve more concurrent requests per vCPU; watch JDBC pool size, which becomes the real limit.

### Deployments

| Strategy | How | When |
|---|---|---|
| **Rolling** (ECS default) | Replace tasks in batches controlled by `minimumHealthyPercent` / `maximumPercent`; **deployment circuit breaker** rolls back automatically if new tasks fail to become healthy | Default; cheap |
| **ECS native blue/green** | ECS starts the green revision alongside blue, can shift test traffic first, then production traffic, keeps blue for a **bake time** for instant rollback; **lifecycle hooks** (Lambda functions or pauses) run checks at each stage | Order path and anything where a bad deploy is expensive |
| **CodeDeploy blue/green** | The older path for ECS blue/green with canary/linear traffic shifting | Existing setups; compare with native blue/green for new ones |
| **ECS Express Mode** | One call creates a Fargate service, ALB, scaling and networking with opinionated defaults | Simple services, prototypes; the AWS-recommended successor for App Runner users |

Blue/green temporarily doubles capacity; budget for it. Database migrations must be backward compatible (expand, deploy, contract) because blue and green run against the same schema.

---

## 2. S3

- Object storage for **statements, contract notes, tax reports, exports, data lake files** and claim-check payloads.
- **Block Public Access** on at account level; bucket policies with `aws:SecureTransport` deny for non-TLS; SSE-KMS with bucket keys to cut KMS request cost.
- **Versioning** + **Object Lock** (compliance mode) for records that must be immutable for a retention period; **lifecycle rules** to Infrequent Access / Glacier classes.
- Event notifications (or EventBridge) to trigger processing; **presigned URLs** so the app never streams large files through itself.
- Strong read-after-write consistency for all operations.

## 3. ElastiCache (Valkey / Redis OSS / Memcached)

- In-memory cache in the VPC: latest quotes and FX rates, session data, rate limiting counters, idempotency fast-path.
- **Cache-aside** with TTLs; never the system of record for balances.
- Cluster mode for horizontal scaling; Multi-AZ with automatic failover; encryption in transit and at rest; AUTH/IAM auth.
- Serverless option removes node sizing for spiky use.

## 4. Secrets Manager vs Parameter Store

| | Secrets Manager | SSM Parameter Store |
|---|---|---|
| For | Credentials that must rotate (DB passwords, API keys) | Configuration, feature flags, non-rotating values (`SecureString` for small secrets) |
| Rotation | Built in (Lambda-based, managed rotation for RDS/Aurora) | No |
| Cross-account sharing | Resource policies | Limited (advanced tier sharing) |
| Cost | Per secret per month + API calls | Standard tier free; advanced tier paid |

Cache secrets in the application (Secrets Manager caching client, Lambda extension) to avoid per-request API calls and throttling.

## 5. KMS

- **Envelope encryption:** KMS keys never leave KMS; services ask KMS for a data key, encrypt data with it locally, store the encrypted data key next to the data.
- **AWS managed keys** (zero effort) vs **customer managed keys** (you control the key policy, rotation, cross-account grants, and you see every use in CloudTrail). Regulated data usually needs customer managed keys.
- **Key policy** is the root of access; IAM policies only work if the key policy delegates to the account.
- Request rate quotas exist per region; high-volume SSE-KMS on S3 should use **bucket keys**.
- Multi-region keys when encrypted data must be decrypted in a DR region.

## 6. Cognito

- **User pools:** sign-up/sign-in, MFA, password policies, hosted UI, federation (social, SAML, OIDC); issue **JWTs** (ID and access tokens) that API Gateway JWT/Cognito authorizers or Spring Security resource servers validate.
- **Identity pools:** exchange a login for temporary AWS credentials (e.g., direct S3 uploads from the app).
- Customer identity for Acme Invest: user pool with MFA, custom attributes for `accountId` mapping, advanced security features for risk-based auth. Step-up authentication for trades and withdrawals is enforced by the backend, not only the client.

## 7. CloudFront

- CDN and edge entry point: static web app from S3 (origin access control), API caching for cacheable reads (instrument reference data, short-TTL quotes), TLS termination, HTTP/2 and HTTP/3.
- **AWS WAF** and **Shield** at the edge: rate-based rules, managed rule groups, bot control.
- Origin failover groups for static content; signed URLs/cookies for private documents.

## 8. Route 53

- DNS + health checks. Routing policies: **simple, weighted** (gradual migrations), **latency-based** (nearest region), **failover** (active-passive DR), **geolocation/geoproximity** (country-specific endpoints for regulatory reasons), multivalue.
- Alias records to ALB/CloudFront/API Gateway (no charge for alias queries to AWS resources, and they track the target's IPs).
- Route 53 Application Recovery Controller adds readiness checks and routing controls for controlled regional failover.
- Private hosted zones for internal names.
