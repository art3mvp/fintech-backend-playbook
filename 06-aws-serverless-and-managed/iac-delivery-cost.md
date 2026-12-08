# Infrastructure as code, delivery and cost

Back to [README](README.md).

---

## 1. Terraform vs CDK vs SAM / CloudFormation

| | Terraform (HCL) | AWS CDK (Java, TypeScript, Python, ...) | SAM | CloudFormation (raw) |
|---|---|---|---|---|
| Model | Declarative HCL, provider plugins, **state file** you manage (S3 backend + locking) | Imperative code that **synthesises CloudFormation**; state lives in CloudFormation | CloudFormation transform with short syntax for Lambda, API, events | Declarative YAML/JSON; AWS manages state |
| Scope | Multi-cloud and SaaS (Datadog, GitHub, Kafka topics...) | AWS (plus CDK for Terraform / cdk8s variants) | Serverless apps | AWS |
| Abstractions | Modules | Constructs (L1 raw, L2 sensible defaults, L3 patterns), `grant*` methods generate least-privilege IAM | Policy templates, event sources | None |
| Drift / rollback | `plan` shows diff; no automatic rollback | CloudFormation change sets, automatic rollback on failure | Same as CloudFormation | Same |
| Local dev | - | `cdk synth`, unit tests on templates | `sam local invoke`, `sam local start-api`, `sam sync` | - |
| Typical fit | Platform teams, networking, multi-account baselines, orgs with existing Terraform | App teams who want typed code (Java CDK fits a Java team) | Lambda-centric services | Rarely hand-written today |

Practical guidance:

- **Pick one per layer, not one per developer.** Common split: Terraform for the landing zone, networking, shared clusters (MSK, Aurora, ECS cluster); SAM or CDK inside each service repo for its own functions, queues, tables and alarms.
- **CDK in Java** lets the team test infrastructure with JUnit (`Template.fromStack(stack).hasResourceProperties(...)`) and write least-privilege IAM via `table.grantReadWriteData(fn)`. The downside is an extra abstraction to understand when something goes wrong in CloudFormation.
- **State is a security asset** in Terraform: encrypt the backend, restrict who can read it (it may contain secrets), lock it.
- Never click-ops in prod. If someone changes something in the console, drift detection should flag it.

Short CDK (Java) example equivalent to part of the SAM template:

```java
public class PortfolioStack extends Stack {
    public PortfolioStack(Construct scope, String id, StackProps props) {
        super(scope, id, props);

        var table = Table.Builder.create(this, "Portfolio")
                .partitionKey(Attribute.builder().name("pk").type(AttributeType.STRING).build())
                .sortKey(Attribute.builder().name("sk").type(AttributeType.STRING).build())
                .billingMode(BillingMode.PAY_PER_REQUEST)
                .timeToLiveAttribute("expiresAt")
                .pointInTimeRecoverySpecification(PointInTimeRecoverySpecification.builder()
                        .pointInTimeRecoveryEnabled(true).build())
                .removalPolicy(RemovalPolicy.RETAIN)
                .build();

        var dlq = Queue.Builder.create(this, "FillEventsDlq")
                .retentionPeriod(Duration.days(14)).build();
        var queue = Queue.Builder.create(this, "FillEvents")
                .visibilityTimeout(Duration.seconds(185))
                .deadLetterQueue(DeadLetterQueue.builder().queue(dlq).maxReceiveCount(5).build())
                .build();

        var fn = Function.Builder.create(this, "ApplyFill")
                .runtime(Runtime.JAVA_21)
                .architecture(Architecture.ARM_64)
                .memorySize(2048)
                .timeout(Duration.seconds(30))
                .handler("com.acme.invest.portfolio.lambda.FillEventsSqsHandler::handleRequest")
                .code(Code.fromAsset("../lambda/target/acme-invest-lambdas-1.0.0-SNAPSHOT.jar"))
                .snapStart(SnapStartConf.ON_PUBLISHED_VERSIONS)
                .environment(Map.of("POSITIONS_TABLE", table.getTableName())) // + IDEMPOTENCY_TABLE, omitted for brevity
                .build();

        table.grantWriteData(fn); // generated IAM scoped to this table's ARN (broader than hand-written actions)

        // SnapStart only applies to published versions: point the trigger at an alias, not at $LATEST.
        var live = Alias.Builder.create(this, "Live")
                .aliasName("live")
                .version(fn.getCurrentVersion())
                .build();
        live.addEventSource(SqsEventSource.Builder.create(queue)
                .batchSize(25)
                .maxBatchingWindow(Duration.seconds(5))
                .reportBatchItemFailures(true)
                .maxConcurrency(20)
                .build());
    }
}
```

Note the trade-off visible in that last comment: `grant*` helpers are convenient and resource-scoped but grant a set of actions wider than strictly needed; for sensitive tables, write the policy statement explicitly as in the [SAM template](snippets/sam/template.yaml).

---

## 2. Environments

- **One AWS account per environment** (dev, staging, prod; plus sandbox accounts for experiments). Same IaC, different parameters (sizes, retention, alarm thresholds, domain names).
- Configuration differences live in parameters (SSM Parameter Store, tfvars, CDK context), **never in code branches**.
- **Promote artifacts, not source:** the jar/image built once (image referenced by digest, Lambda published version) moves through environments. Rebuilding per environment means prod runs something that was never tested.
- Ephemeral preview environments per pull request are feasible for serverless stacks (cheap at idle); for MSK/Aurora-based stacks, share those and isolate by topic/schema prefix.
- Data in non-prod is synthetic or masked; never copy production customer data into dev.

---

## 3. CI/CD pipeline shape

```mermaid
flowchart LR
    PR[Pull request] --> B[Build + unit tests<br/>mvn verify]
    B --> SA[Static analysis<br/>SAST, dependency + licence scan,<br/>IaC scan: cfn-lint / tflint / checkov]
    SA --> PKG[Package<br/>jar to artifact store, image to ECR<br/>signed, SBOM]
    PKG --> PLAN[IaC plan / change set<br/>policy-as-code checks]
    PLAN --> DEV[Deploy dev]
    DEV --> IT[Integration + contract tests<br/>against real AWS]
    IT --> STG[Deploy staging]
    STG --> PERF[Load + resilience tests<br/>market-open profile]
    PERF --> APPROVE{Approval<br/>change record}
    APPROVE --> PROD[Prod canary<br/>Lambda alias 10% / ECS blue-green]
    PROD --> WATCH[Bake time<br/>alarms: errors, p99, DLQ depth]
    WATCH -- alarm --> RB[Automatic rollback]
    WATCH -- healthy --> FULL[100% traffic]
```

Key properties:

- **CI authenticates with OIDC** to a deploy role per account; no long-lived keys in the CI system.
- **Lambda progressive delivery:** publish a version, shift the `live` alias gradually (SAM `DeploymentPreference` with CodeDeploy: canary or linear), with CloudWatch alarms as rollback triggers and optional pre/post-traffic hook functions.
- **ECS progressive delivery:** native blue/green with test traffic, bake time and lifecycle hooks, or rolling with circuit breaker rollback.
- **Database migrations** run as a separate, backward-compatible step (expand/contract) before the app deploy; the old version must work with the new schema.
- **Event contracts** are checked in CI (schema compatibility for Kafka/EventBridge events) so a producer cannot break consumers.
- Deploy outside the opening auction if you can; freeze windows around known high-risk days.

---

## 4. Cost awareness: what drives the bill

| Driver | Why it surprises people | Mitigation |
|---|---|---|
| **Always-on compute** (Fargate tasks, EC2, MSK brokers, Aurora instances) | Non-prod running 24/7 at prod size | Right-size, Graviton, scale non-prod to zero at night, Savings Plans for the steady baseline |
| **NAT gateway** | Per-GB processing on every call to AWS APIs or the internet from private subnets | Gateway endpoints for S3/DynamoDB (free), interface endpoints for chatty services, keep Lambdas out of VPCs unless needed |
| **Data transfer** | Cross-AZ traffic is charged (Kafka replication, chatty services across AZs), internet egress, cross-region replication | Keep chatty pairs AZ-aware where possible, compress, cache at CloudFront |
| **CloudWatch Logs** | Ingestion per GB; DEBUG logs in prod; infinite retention by default | Log levels, sampling, retention policies, structured logs with fewer bytes |
| **Lambda** | Over-provisioned memory, provisioned concurrency left on 24/7, INIT now billed, tiny batches | Power tuning, scheduled provisioned concurrency, larger SQS batches with batching window |
| **API Gateway** | Per-request pricing at high steady RPS | HTTP API where features allow, ALB for container backends, CloudFront caching |
| **DynamoDB** | On-demand at high steady throughput; scans; large items; GSIs that copy everything | Provisioned capacity + auto scaling for steady tables, projections, access-pattern-first design, TTL |
| **Step Functions Standard** | Per state transition at high volume | Express for high-rate short flows; fewer, coarser states |
| **KMS** | Per-request charges for SSE-KMS on hot S3 paths | S3 bucket keys, data-key caching |
| **Forgotten resources** | Old snapshots, unattached volumes, idle load balancers, test stacks | Tags (`service`, `owner`, `stage`), AWS Budgets per account, Cost Explorer reviews, cleanup automation |

Habits worth stating in an interview: tag everything with `service` and `owner`; budget alerts per account; look at the **top five cost lines monthly**; estimate the cost of a design before building it (requests per day x price per request is a five-minute calculation that prevents bad surprises).
