# Networking, security and reliability

Back to [README](README.md).

---

## 1. VPC layout

```mermaid
flowchart TB
    subgraph VPC["VPC 10.20.0.0/16 (prod workload account)"]
      direction TB
      subgraph AZa[AZ a]
        PUBa[public subnet<br/>ALB node, NAT GW]
        APPa[private app subnet<br/>ECS tasks, VPC Lambdas]
        DATAa[private data subnet<br/>Aurora writer, MSK broker, cache]
      end
      subgraph AZb[AZ b]
        PUBb[public subnet]
        APPb[private app subnet]
        DATAb[private data subnet<br/>Aurora reader, MSK broker]
      end
      subgraph AZc[AZ c]
        PUBc[public subnet]
        APPc[private app subnet]
        DATAc[private data subnet<br/>Aurora reader, MSK broker]
      end
      GWE[Gateway endpoints<br/>S3, DynamoDB]
      IFE[Interface endpoints<br/>SQS, Secrets Manager, KMS, ECR, Logs, STS]
    end
    IGW[Internet gateway] --- PUBa & PUBb & PUBc
    APPa & APPb & APPc --> GWE
    APPa & APPb & APPc --> IFE
```

- **Subnets are per AZ.** Three tiers (public, private app, private data) in at least two, ideally three AZs. Route tables decide what is "public": a public subnet has a route to the internet gateway.
- **NAT gateway** gives private subnets outbound internet. One per AZ for resilience (cross-AZ NAT traffic costs money and couples AZ failures). NAT charges per hour **and per GB processed**: a top cost item.
- **VPC endpoints:** *gateway endpoints* (S3, DynamoDB) are route-table entries with no hourly charge; *interface endpoints* (PrivateLink) are ENIs with private IPs for most other services, priced per hour per AZ plus per GB. Endpoint policies can restrict which buckets/tables are reachable (data exfiltration control).
- **Security groups** are stateful, attached to ENIs, allow-only. Reference other security groups instead of CIDRs: `alb-sg -> app-sg:8080 -> db-sg:5432`. **Network ACLs** are stateless subnet-level filters; keep them simple (coarse deny rules only).
- **Connectivity between VPCs/accounts:** VPC peering (simple, non-transitive), **Transit Gateway** (hub and spoke at scale), PrivateLink (expose one service without network-level access), VPC Lattice (service-to-service networking with auth policies).
- Plan **CIDR ranges** centrally (IPAM) so VPCs across accounts and regions never overlap.

---

## 2. IAM

### Principals and roles

- **Humans:** IAM Identity Center (SSO) with permission sets per account; no IAM users with long-lived keys.
- **Workloads:** one **role per workload** (Lambda execution role, ECS task role, ECS execution role), assumed via a trust policy by the service principal.
- **CI/CD:** OIDC federation from the CI system to a deploy role per account (no stored access keys).

### Policy anatomy

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Sid": "ApplyFillsToOwnTableOnly",
      "Effect": "Allow",
      "Action": ["dynamodb:PutItem", "dynamodb:UpdateItem", "dynamodb:ConditionCheckItem"],
      "Resource": "arn:aws:dynamodb:eu-central-1:111122223333:table/acme-prod-portfolio",
      "Condition": {
        "ForAllValues:StringLike": { "dynamodb:LeadingKeys": ["ACCOUNT#*", "FILL#*"] }
      }
    },
    {
      "Sid": "DecryptWithPortfolioKeyViaDynamoDbOnly",
      "Effect": "Allow",
      "Action": ["kms:Decrypt", "kms:GenerateDataKey"],
      "Resource": "arn:aws:kms:eu-central-1:111122223333:key/1234abcd-12ab-34cd-56ef-1234567890ab",
      "Condition": { "StringEquals": { "kms:ViaService": "dynamodb.eu-central-1.amazonaws.com" } }
    }
  ]
}
```

| Element | Meaning |
|---|---|
| `Effect` | `Allow` or `Deny` |
| `Action` | API operations (`service:Operation`), wildcards possible but avoid them |
| `Resource` | ARNs the statement applies to; `*` only where the API has no resource-level permissions |
| `Condition` | Context keys: `aws:SourceArn`, `aws:SourceAccount`, `aws:PrincipalOrgID`, `aws:SecureTransport`, `kms:ViaService`, service-specific keys like `dynamodb:LeadingKeys` |
| `Principal` | Only in resource-based policies (S3 bucket, SQS queue, KMS key, Lambda function) and trust policies |

**Evaluation logic:** an explicit `Deny` anywhere wins; otherwise the request needs an `Allow` from the applicable identity or resource policy, and must also be permitted by every applicable guardrail (SCPs / RCPs in Organizations, permission boundaries, session policies). Default is implicit deny.

**Resource policies + confused deputy:** when a service acts on your behalf (EventBridge sending to SQS, SNS invoking Lambda, Scheduler assuming a role), restrict with `aws:SourceArn` / `aws:SourceAccount` so another customer's resource cannot make the service act on yours. The SAM template does this on the queue policy.

**Least privilege in practice:** start from the actions the code calls, scope to specific ARNs, add conditions; use IAM Access Analyzer to generate policies from CloudTrail activity and to find unused access and public/cross-account exposure.

---

## 3. Encryption

- **In transit:** TLS 1.2+ everywhere. ACM certificates on CloudFront/ALB/API Gateway; TLS to Aurora (`sslmode=verify-full`), MSK (TLS listeners, IAM auth), ElastiCache (in-transit encryption). Bucket and queue policies deny `aws:SecureTransport = false`.
- **At rest:** KMS-backed encryption on DynamoDB, S3, Aurora, SQS, SNS, EBS, MSK, ElastiCache, CloudWatch Logs. Use **customer managed keys** for regulated data: key policy control, CloudTrail audit of every use, ability to revoke.
- **Application-level / field-level** encryption for especially sensitive fields (national ID, IBAN) so that DB administrators and logs never see plaintext; tokenisation where search is needed.
- **Never log** secrets, tokens, full card or account numbers.

---

## 4. Multi-account setup (high level)

```mermaid
flowchart TB
    ORG[AWS Organizations<br/>management account: billing, Control Tower]
    ORG --> SEC[Security OU]
    ORG --> INF[Infrastructure OU]
    ORG --> WL[Workloads OU]
    ORG --> SBX[Sandbox OU]
    SEC --> AUD[Audit / security tooling<br/>GuardDuty, Security Hub admin]
    SEC --> LOG[Log archive<br/>CloudTrail org trail, Config]
    INF --> NET[Network<br/>Transit Gateway, DNS, egress]
    INF --> SHR[Shared services<br/>CI/CD, ECR, artifact store]
    WL --> DEV[acme-invest-dev]
    WL --> STG[acme-invest-staging]
    WL --> PRD[acme-invest-prod]
```

- **Accounts are the strongest isolation boundary** (blast radius, quotas, billing, IAM). Environments are separate accounts, not separate VPCs in one account.
- **SCPs** as guardrails (deny leaving the organisation, deny disabling CloudTrail/GuardDuty, deny regions you do not use, deny unencrypted resources where possible).
- Central logging (CloudTrail organisation trail, Config, VPC flow logs) into a locked log-archive account.
- Control Tower (or an equivalent landing zone) creates and baselines accounts consistently.

---

## 5. Reliability

### Multi-AZ first

A region has multiple isolated AZs. Design so that losing one AZ is a non-event:

- Stateless compute spread across AZs with enough headroom (N+1: with 3 AZs, each must be able to absorb a third more load).
- Aurora: writer + readers in other AZs, automatic failover (typically tens of seconds; clients must reconnect: test it).
- MSK: brokers in 3 AZs, replication factor 3, `min.insync.replicas = 2`, `acks=all` producers.
- DynamoDB, SQS, SNS, EventBridge, Lambda, Step Functions, S3 are regional services that already replicate across AZs.

### Multi-region strategies

| Strategy | What runs in the second region | RTO / RPO (order of magnitude) | Cost | Notes |
|---|---|---|---|---|
| **Backup and restore** | Nothing; backups copied cross-region (AWS Backup, snapshots) | Hours / hours | Lowest | Must be rehearsed; IaC must rebuild everything |
| **Pilot light** | Data replicated continuously (Aurora Global Database, DynamoDB global tables, S3 replication); compute off or minimal | Tens of minutes / seconds-minutes | Low | Scale up compute on failover |
| **Warm standby** | Full stack running at reduced capacity, data replicated | Minutes / seconds | Medium | Can serve some traffic for testing |
| **Multi-site active/active** | Full stack serving traffic in both regions | Near zero / near zero (depends on data model) | Highest | Write conflicts: needs per-account home region, or conflict-free data design, or a strongly consistent multi-region store |

Choosing:

- **RTO** = maximum acceptable downtime; **RPO** = maximum acceptable data loss window. They are business decisions per capability, not one number for the whole platform.
- For Acme Invest: order placement during market hours may justify warm standby; statements and analytics can be backup-restore; the **ledger (orders, fills, cash) needs RPO close to zero**, which means synchronous or strongly consistent replication for that data, or accepting that a failover pauses trading until reconciliation.
- Active-active for balances is hard: two regions accepting withdrawals for the same account concurrently can overspend. Typical answer: each account has a **home region** (writes go there; the other region is standby for it), or use a database designed for multi-region strong consistency and accept its latency (check current options such as Aurora DSQL or DynamoDB global tables with multi-region strong consistency, and their constraints).
- **Failover mechanics:** Route 53 failover/health checks or Application Recovery Controller; runbooks; regular game days. An untested DR plan is a hope.

### Resilience patterns inside the system

- Timeouts on every remote call, retries with exponential backoff + jitter (the AWS SDK does this by default; tune it), circuit breakers, bulkheads (separate pools/concurrency per dependency).
- Load shedding and back-pressure: queues between services, reserved/maximum concurrency on Lambdas, ALB/API Gateway throttles.
- **Static stability:** keep working with the capacity you have when a control plane is impaired (pre-provision for market open rather than relying on scale-out at 09:00).

### Quotas

- Every service has quotas, many per region and per account (Lambda concurrency, API Gateway RPS, EventBridge PutEvents rate, SQS FIFO throughput, KMS request rate, ENIs, Elastic IPs, ECS tasks).
- Use **Service Quotas** to view and request increases; create CloudWatch alarms on quota usage metrics; raise them in every account/region you might fail over to (a DR region with default quotas is a trap).
- Load test to the target peak (market open, index rebalance days) to find the quota you forgot.

---

## 6. Well-Architected Framework in brief

| Pillar | Key question for Acme Invest |
|---|---|
| **Operational excellence** | Can we deploy safely many times a day, observe every order end-to-end, and run incidents with runbooks? |
| **Security** | Least privilege per workload, encryption everywhere, detective controls (GuardDuty, Security Hub, CloudTrail), incident response for leaked credentials |
| **Reliability** | Multi-AZ, tested DR to agreed RTO/RPO, quotas managed, idempotent retries |
| **Performance efficiency** | Right compute model per workload (Lambda vs containers), caching, Graviton, measured not guessed |
| **Cost optimisation** | Tags and budgets per account, Savings Plans for steady compute, scale to zero where possible, review top cost lines monthly |
| **Sustainability** | Use managed and right-sized resources, scale down off-hours, Graviton, avoid storing data forever |

There are also **lenses** (Serverless Applications, Financial Services) that add domain-specific questions; the Financial Services lens is worth skimming before a broker interview.
