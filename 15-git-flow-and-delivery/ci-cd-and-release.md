# CI/CD: pipeline, promotion, migrations, deployment strategies, flags, change management, DORA, GitOps

Back to [README](README.md). Workflows: [`ci-cd.yml`](snippets/order-service/.github/workflows/ci-cd.yml),
[`_deploy.yml`](snippets/order-service/.github/workflows/_deploy.yml),
[`release.yml`](snippets/order-service/.github/workflows/release.yml). Flags: [`snippets/order-service/src/main/java/com/acme/invest/order/`](snippets/order-service/src/main/java/com/acme/invest/order/).

Definitions you should not mix up:

- **Continuous integration**: everyone merges to the main line frequently (at least daily) and every merge is
  verified by an automated build and tests. It is a practice, not a tool; long-lived branches with CI servers are
  not CI.
- **Continuous delivery**: every change that passes the pipeline *could* go to production at the push of a button.
- **Continuous deployment**: every change that passes the pipeline *does* go to production automatically.

## 1. Pipeline stages

```mermaid
flowchart LR
  A[Commit / PR] --> B[Build + unit tests]
  B --> C[Static analysis<br/>lint, SAST]
  B --> D[Integration tests<br/>Testcontainers]
  B --> E[Dependency / secret scan]
  C & D & E --> F[Package once<br/>image tagged by SHA, SBOM, sign]
  F --> G[Deploy dev + smoke]
  G --> H[Deploy staging + smoke<br/>+ e2e / perf]
  H --> I{Prod approval}
  I --> J[Deploy prod: canary]
  J --> K[Smoke + SLO watch]
  K -->|healthy| L[Full rollout]
  K -->|unhealthy| M[Automatic rollback]
```

| Stage | What and why | Fail fast? |
|---|---|---|
| Build + unit | compile, unit tests (ms each), coverage report. Minutes. | yes, first |
| Static analysis | formatter/linter, CodeQL/Sonar SAST, ArchUnit rules (e.g. domain does not depend on web) | parallel |
| Integration | real Postgres/Kafka in Testcontainers, contract tests (consumer-driven / schema compatibility) | parallel |
| Security scans | dependency CVEs (SCA), licences, secrets, IaC misconfig, container image scan | parallel |
| Package | build the image **once**, tag with the commit SHA, push, generate SBOM, sign / attest provenance | after all gates |
| Deploy | same artefact to each environment, environment config injected | per env |
| Smoke | a few synthetic, side-effect-free checks right after deploy (health, a quote, a dry-run validation) | gate |

Principles: fastest checks first, parallelise the rest, the pipeline must be **deterministic** (pinned
dependency versions, pinned action SHAs, no "latest"), and a red main line is everyone's top priority.

## 2. Artefact immutability and promotion

**Build once, promote the same bits.** The image that passed tests in staging is, byte for byte, the
image that runs in production. Rebuilding per environment can pull different dependency versions or base
images and invalidates your testing.

- Identify artefacts by **digest** (`@sha256:...`), tag them with the commit SHA; registry **tag immutability** on.
- "Promotion" = recording that digest X is approved for environment Y (a deploy of the same digest, plus
  an extra tag like `1.4.0` added to the existing manifest). See `release.yml`, which re-tags in ECR without
  pulling or rebuilding.
- Every running pod can answer "which commit am I?" (`/actuator/info` with git info, image labels).
- Supply chain: SBOM per image, signed images / provenance attestations, admission policy in the cluster that
  only admits images from your registry that the pipeline signed.

## 3. Environment configuration

- The artefact contains **no environment-specific values**. Config comes from the environment: Spring
  profiles + environment variables, Kubernetes ConfigMaps, AWS Parameter Store/AppConfig; **secrets** from a
  secrets manager (AWS Secrets Manager, Vault) injected at runtime, never in the image or repo.
- Keep environments as similar as possible (same chart, same image, differing only by a values file),
  so that "works in staging" means something.
- Config changes are changes: versioned, reviewed and deployed through a pipeline, with the same audit trail.
- Pipelines authenticate to clouds with **OIDC federation** (short-lived role credentials scoped per
  environment), not long-lived access keys in CI secrets.

## 4. Database migrations in the pipeline

Tools: Flyway or Liquibase, versioned SQL in the repo, applied automatically.

- **Where they run**: a dedicated step/Job before the new version starts (Helm pre-upgrade hook, an init
  step in the pipeline, or Flyway on app startup with a single instance holding the lock). A separate step
  gives clearer failure handling and does not need DDL rights in the app's runtime credentials.
- **Backward compatibility is mandatory** during rolling, blue/green and canary deploys: old and new code run
  against the same schema at the same time. Use **expand/contract**:
  1. Expand: add nullable column `orders.time_in_force` / new table. Old code ignores it.
  2. Deploy code that writes both and reads new with fallback; backfill in batches.
  3. Switch reads; stop writing old.
  4. Contract: drop the old column in a **later** release, once no running version uses it.
- Never edit an applied migration; add a new one. Large-table operations: check locking behaviour
  (e.g. concurrent index creation in Postgres) and run backfills as throttled jobs.
- **Rollback**: code can roll back, the schema usually rolls forward. Expand/contract is what makes code
  rollback safe without a down-migration.

## 5. Deployment strategies

```mermaid
flowchart TB
  subgraph Rolling
    R1[v1 v1 v1 v1] --> R2[v2 v1 v1 v1] --> R3[v2 v2 v1 v1] --> R4[v2 v2 v2 v2]
  end
  subgraph BlueGreen[Blue/green]
    BG1[LB -> blue v1<br/>green v2 idle, tested] --> BG2[switch LB -> green v2<br/>blue kept for fast switch-back]
  end
  subgraph Canary
    C1[1% -> v2] --> C2[10% -> v2] --> C3[50% -> v2] --> C4[100% -> v2]
  end
```

| Strategy | How | Pros | Cons | Fits |
|---|---|---|---|---|
| **Rolling** | replace instances in batches (Kubernetes default, `maxSurge`/`maxUnavailable`) | no extra capacity, simple | mixed versions during rollout; rollback = another rollout; failures hit a growing share | most stateless services |
| **Blue/green** | full new stack, switch traffic at once | instant switch and switch-back, test the new stack before traffic | double capacity; shared DB still needs compatible schema; long-lived connections/consumers need draining | services where instant rollback matters, risky releases |
| **Canary** | small % of traffic to new version, watch metrics, increase | real-traffic validation with small blast radius; automatable analysis | needs good metrics, traffic splitting (mesh/ALB weights), and enough traffic for statistics | high-traffic, high-risk services (order placement) |

Kafka consumers are a special case: a "canary" consumer in the same group takes whole partitions, not a
percentage of messages. Canary there means one instance on the new version, or a shadow consumer group
that processes and compares without side effects.

### Rollback vs roll-forward

- **Rollback**: redeploy the previous artefact (or switch back blue/green, or abort the canary). Fastest when the
  failure is clearly caused by the deploy, and only safe if the previous version is compatible with the current
  schema and the events/data the new version already produced.
- **Roll-forward**: ship a fix as a new version. Needed when rollback is unsafe (irreversible migration, new
  event format already consumed downstream) or when the fix is trivial and the pipeline is fast.
- **Flag off**: often the best "rollback": the code stays deployed, the behaviour is switched off in seconds.
- Decide the rollback path **before** deploying (the PR template asks for it). Mid-incident, prefer restoring
  service (rollback / flag off) over debugging in production.

## 6. Feature flags: decoupling deploy from release

- **Deploy** = put new code on production servers. **Release** = expose behaviour to users.
  Flags make them separate decisions: deploy daily, release when product/compliance is ready, per country,
  per segment, gradually.
- Uses: release toggles (hide unfinished work on trunk), ops toggles / kill switches, experiments,
  permission/entitlement toggles. Each has a different lifetime and owner ([`Flag.java`](snippets/order-service/src/main/java/com/acme/invest/order/flags/Flag.java)).
- Implementation rules (see [`RoutingService.java`](snippets/order-service/src/main/java/com/acme/invest/order/routing/RoutingService.java)):
  evaluate at one decision point; stable bucketing by account; safe defaults when the flag service is down;
  log/record which path an order took; test both paths; remove release flags promptly (a test fails when a
  release flag passes its `removeBy` date: [`FlagHygieneTest`](snippets/order-service/src/test/java/com/acme/invest/order/flags/FlagHygieneTest.java)).
- Hide the vendor behind an interface; OpenFeature is the vendor-neutral standard API.
- Risks: combinatorial explosion of untested paths, stale flags, flag changes that bypass change control.
  In a regulated firm **a flag flip that changes client-facing behaviour is a production change** and needs
  the same approval and audit trail (flag platforms keep an audit log; restrict who can flip prod flags).

Runnable demo: `FlagRolloutDemo` (10% rollout to ES accounts, stable bucketing, kill switch).

## 7. Change management in regulated firms

Regulators and auditors (financial supervisors, SOX-style controls for listed companies, EU DORA, the
*Digital Operational Resilience Act*, for ICT risk in financial entities; not the same thing as the DORA
metrics below) expect that production changes are **authorised, tested, traceable and performed with
segregation of duties**. The modern answer is to encode the controls in the pipeline instead of meetings:

| Control | How the pipeline provides it | Evidence |
|---|---|---|
| Change is linked to a requirement/ticket | PR title/branch must reference a ticket (CI check) | PR + ticket link |
| Peer review (four-eyes) | required approvals, code owners, approval of the latest push, self-approval impossible | PR review record |
| Testing before production | required status checks; promotion only of artefacts that passed staging | pipeline run logs, test reports |
| Segregation of duties | author cannot approve their own PR nor their own prod deployment (environment "prevent self-review"); prod credentials only reachable from the prod environment job | environment approval record, IAM role trust policies |
| Authorised deployment | prod environment requires an approver from a release-approvers group; deploys only from version tags | deployment history |
| Traceability | commit SHA -> image digest -> deployment -> running pod | image labels, deploy summary, `/actuator/info` |
| Emergency changes | documented break-glass path (expedited approval or post-hoc review within N hours) | incident ticket + retrospective approval |
| Integrity of the process itself | workflows and CODEOWNERS owned by platform/security; rulesets changes audited | audit log |

Standard (low-risk, pre-approved) changes flow automatically; normal changes need approval; emergency
changes have a fast path with retrospective review. A good pitch: "automated controls give **more**
assurance than a weekly change board reading a spreadsheet, because they are applied to every change and
leave machine-generated evidence."

## 8. DORA metrics (current model)

From the DevOps Research and Assessment program. Since the 2024 report the model has **five** software
delivery performance metrics in two groups (the classic "four keys" plus rework rate; MTTR was redefined
as *failed deployment recovery time* in 2023):

| Group | Metric | Definition |
|---|---|---|
| Throughput | **Change lead time** | time from a change being committed to it running in production |
| Throughput | **Deployment frequency** | how often changes are deployed to production |
| Throughput | **Failed deployment recovery time** | time to recover from a deployment that failed in production |
| Instability | **Change fail rate** | share of deployments that cause a failure needing immediate intervention |
| Instability | **Deployment rework rate** | share of deployments that are unplanned, made to fix a user-facing bug in production |

What to say about them:

- The central finding: speed and stability are **not** a trade-off; top performers do well on both.
  Small batches are the mechanism.
- Measure at team/service level, look at trends, never use them to compare or rank individuals or teams
  (they get gamed instantly: split deploys to inflate frequency).
- How Git and delivery choices move them: long-lived branches and release trains increase lead time and batch size
  (which raises change fail rate and recovery time); trunk-based + flags + canary + fast rollback improve all five.
- Check the latest DORA report for the current benchmark bands; they change between reports.

## 9. GitOps in brief

- The **desired state** of each environment (Kubernetes manifests / Helm values with image digests) lives in a
  Git repo. An agent in the cluster (Argo CD, Flux) **pulls** and continuously reconciles the cluster to match.
- Deploy = PR that changes the digest in `envs/prod/order-service/values.yaml`; rollback = `git revert`.
  Review, approval and audit trail come from Git itself. Drift (someone `kubectl edit`s) is detected and reverted.
- Pull model: CI never holds cluster-admin credentials; the cluster pulls from Git and the registry.
- Trade-offs: another repo and tool to run; secrets need a separate solution (External Secrets, sealed secrets);
  orchestrating multi-step releases (migrations, canary analysis) requires add-ons (Argo Rollouts, Flagger, sync hooks).
- In the workflows here, CI pushes with `helm upgrade`. The GitOps variant replaces `_deploy.yml`'s Helm step
  with "open a PR bumping the digest in the environments repo".
