# 15 - Git flow and delivery

## What you must be able to say

1. Git stores **snapshots** in an immutable, content-addressed object store; branches are movable pointers, `HEAD` says where you are, and the reflog makes almost every local mistake recoverable.
2. Merge preserves history and is safe on shared branches; rebase and squash rewrite it and belong on private work. Undo shared mistakes with `revert`, never `reset` + force push.
3. Git flow (develop/feature/release/hotfix) fits software shipped as **versions** (mobile apps, scheduled regulated releases); continuously deployed backend services do better with **trunk-based / GitHub flow + feature flags**.
4. A good pipeline builds **one immutable artefact** per commit, gates it with tests and scans, promotes the same digest dev -> staging -> prod, deploys progressively (canary/blue-green) with a rehearsed rollback, and **decouples deploy from release** with flags.
5. In a regulated firm, compliance comes from **automated controls and evidence** (four-eyes review, segregation of duties, approvals, traceability), measured outcomes come from the five **DORA metrics**, and neither requires a slow branching model.

## Map of this directory

| File | What it covers |
|---|---|
| [git-internals-and-commands.md](git-internals-and-commands.md) | objects, refs, HEAD, three trees, reflog; merge vs rebase vs squash with diagrams; interactive rebase, cherry-pick, revert vs reset, stash, bisect, worktrees, tags, conflicts, force-with-lease, recovery; cheat sheet |
| [branching-models.md](branching-models.md) | Git flow walkthrough (feature, release, hotfix with gitGraph diagrams), GitHub flow, GitLab flow, trunk-based; comparison; "which would you choose" |
| [collaboration.md](collaboration.md) | small PRs, PR description, review etiquette, CODEOWNERS, branch protection, Conventional Commits, SemVer, changelogs, monorepo vs polyrepo |
| [ci-cd-and-release.md](ci-cd-and-release.md) | pipeline stages, immutability and promotion, config, DB migrations, rolling/blue-green/canary, rollback vs roll-forward, flags, regulated change management, DORA metrics, GitOps |

Snippets (Acme Invest `order-service`):

| Snippet | Purpose |
|---|---|
| [`snippets/scripts/gitflow-cycle.sh`](snippets/scripts/gitflow-cycle.sh) | Full Git flow feature -> release -> hotfix cycle in plain Git against a local bare "origin"; tested |
| [`snippets/scripts/git-recovery-drills.sh`](snippets/scripts/git-recovery-drills.sh) | 10 drills: reset + reflog, reset modes, stash, revert, cherry-pick -x, autosquash, force-with-lease rejection, bisect run, worktree, deleted branch recovery, tags; tested |
| [`.gitignore`](snippets/order-service/.gitignore), [`.gitattributes`](snippets/order-service/.gitattributes) | Java/Spring Boot ignores; line endings, binary and generated files |
| [`.github/pull_request_template.md`](snippets/order-service/.github/pull_request_template.md) | PR template with risk and release plan for a trading service |
| [`.github/CODEOWNERS`](snippets/order-service/.github/CODEOWNERS) | Team ownership incl. money code, contracts, migrations, pipeline files |
| [`.github/workflows/ci-cd.yml`](snippets/order-service/.github/workflows/ci-cd.yml) | Build + Testcontainers ITs, Maven cache, CodeQL, dependency review / OWASP check, image built once by SHA, deploy dev/staging |
| [`.github/workflows/_deploy.yml`](snippets/order-service/.github/workflows/_deploy.yml) | Reusable deploy: environment-gated (manual approval for prod), OIDC to AWS, Helm, smoke test, deploy record |
| [`.github/workflows/release.yml`](snippets/order-service/.github/workflows/release.yml) | On `vX.Y.Z` tags: verify tag, promote the tested RC image (no rebuild), prod deploy with approval, GitHub Release |
| [`.github/release.yml`](snippets/order-service/.github/release.yml) | Release-notes categories |
| [`snippets/docs/commit-message-examples.md`](snippets/docs/commit-message-examples.md) | Conventional Commits, good and bad |
| [`snippets/docs/branch-protection-checklist.md`](snippets/docs/branch-protection-checklist.md) | Rulesets for branches and tags, with the reason for each rule |
| [`src/main/java/com/acme/invest/order/flags/`](snippets/order-service/src/main/java/com/acme/invest/order/flags/) and [`routing/`](snippets/order-service/src/main/java/com/acme/invest/order/routing/) | Feature flags in Java: flag registry, stable percentage rollout, kill switch, OpenFeature adapter, Spring wiring, runnable demo, flag hygiene test |

## 1. Git in one picture

```mermaid
flowchart LR
  WT[Working tree<br/>files on disk] -- git add --> IX[Index<br/>next snapshot]
  IX -- git commit --> HD[HEAD -> refs/heads/feature/ORD-142 -> commit]
  HD -- git push --> RM[origin/feature/ORD-142]
  RM -- git fetch --> RT[refs/remotes/origin/...]
  HD -. every move logged .-> RL[(reflog<br/>local undo history)]
```

- **Objects** (blob, tree, commit, annotated tag) are immutable and addressed by hash. A commit = root tree +
  parent(s) + metadata. "Changing" history creates new commits.
- **Refs** are pointers: a branch is a file containing a commit hash. `origin/x` is your last-known copy of the remote.
- **The three trees**: HEAD, index, working tree. `reset --soft/--mixed/--hard` moves one, two or three of them.
- **Reflog**: local journal of where HEAD and branches pointed. Your safety net after `reset --hard`, bad rebases,
  deleted branches. It does not protect uncommitted work.

Details, diagrams and every command: [git-internals-and-commands.md](git-internals-and-commands.md).

## 2. Integrating changes

| | Merge `--no-ff` | Rebase | Squash |
|---|---|---|---|
| History | true, non-linear, merge commits | linear, new SHAs | one commit per PR |
| Rewrites commits | no | yes | yes (creates a new one) |
| Safe on shared branches | yes | **no** | for landing a PR only |
| Revert a whole feature | `revert -m 1 <merge>` | revert each commit | revert one commit |
| Used by | Git flow (into develop/main) | updating your own branch | trunk-based / GitHub flow PRs |

Rule: **rewrite only what is private**; on shared branches add commits (`revert`) instead of removing them.
Force push only your own branch, and only with `--force-with-lease` (better: with an explicit expected SHA or `--force-if-includes`).

## 3. Branching models

```mermaid
gitGraph
  commit id: "v1.0.0" tag: "v1.0.0"
  branch develop
  branch "feature/ORD-142"
  commit id: "price band"
  checkout develop
  merge "feature/ORD-142" id: "feature merged"
  branch "release/1.1.0"
  commit id: "bump + fixes"
  checkout main
  merge "release/1.1.0" id: "1.1.0" tag: "v1.1.0"
  checkout develop
  merge "release/1.1.0" id: "back-merge"
  checkout main
  branch "hotfix/1.1.1"
  commit id: "fix"
  checkout main
  merge "hotfix/1.1.1" id: "1.1.1" tag: "v1.1.1"
  checkout develop
  merge "hotfix/1.1.1" id: "back-merge hotfix"
```

- **Git flow**: `main` = released, `develop` = next release; features from/to develop; releases stabilised on
  `release/*` then merged to main (tagged) **and** back to develop; hotfixes from the production tag to main **and**
  develop. Good for versioned products and release windows; costs long-lived divergence, many merges, long lead time.
- **GitHub flow**: `main` always deployable, short branches, PR, deploy. Simple; needs strong CI and quick rollback.
- **GitLab flow**: GitHub flow + environment branches or stable release branches with "upstream first" fixes.
- **Trunk-based**: integrate into trunk at least daily, hide unfinished work behind flags or branch by abstraction,
  release branches (if any) cut from trunk and fed by cherry-picks. Fastest feedback; demands fast CI, good tests, flags.

Full walkthrough, trade-offs, fit (regulated releases, mobile vs backend) and a model answer to
"which would you choose and why": [branching-models.md](branching-models.md).

## 4. Collaboration

- **Small PRs** (one behaviour change; refactor separated; expand/contract for contracts and schemas): better
  reviews, fewer conflicts, easy reverts.
- **Review**: correctness and safety first (money, state transitions, idempotency, security, PII), label severity,
  respond within hours, approve "safe and good enough".
- **CODEOWNERS + branch protection** turn four-eyes into an enforced control. Protect the pipeline files themselves.
- **Conventional Commits** -> automatic SemVer bump and changelog; enforce on PR titles when squash-merging.
- **SemVer** is about the public contract; for services the REST/event contract version matters more than the jar version.
- **Monorepo vs polyrepo**: atomic cross-cutting changes and consistency vs independence and simpler CI; independent
  deployability is a pipeline property either way.

Details: [collaboration.md](collaboration.md).

## 5. Delivery

```mermaid
flowchart LR
  PR[PR] --> CI[build, unit, ITs,<br/>SAST, SCA]
  CI --> IMG[image @sha256<br/>built once]
  IMG --> DEV[dev] --> STG[staging] --> APR{approval<br/>not the author} --> PROD[prod canary] --> FULL[100%]
  PROD -. bad metrics .-> RB[rollback / flag off]
```

- **Build once, promote the digest**; config and secrets come from the environment; CI authenticates with OIDC.
- **Migrations** are backward compatible (expand/contract) because old and new code run together during any rollout.
- **Rolling** (cheap, default), **blue/green** (instant switch, double capacity), **canary** (real traffic, small blast
  radius, needs metrics). Decide rollback vs roll-forward before deploying; a flag off is often the fastest rollback.
- **Feature flags** separate deploy from release: progressive per-country rollout, kill switches; they are code and
  production changes too, so they need ownership, audit and removal.
- **Regulated change management**: ticket link, four-eyes, required checks, segregation of duties (author cannot
  approve own PR or own prod deploy), authorised deployers, end-to-end traceability, emergency path; all as evidence the pipeline produces.
- **DORA metrics (five since 2024)**: change lead time, deployment frequency, failed deployment recovery time
  (throughput); change fail rate, deployment rework rate (instability).
- **GitOps**: desired state in Git, pulled and reconciled by Argo CD/Flux; deploy = PR, rollback = revert.

Details: [ci-cd-and-release.md](ci-cd-and-release.md).

## Common mistakes / red flags

- Rebasing or force-pushing a branch others use; `git push --force` instead of `--force-with-lease`.
- "Fixing" `main` with `reset` + force push instead of `revert`; deleting or moving a published tag.
- Forgetting the back-merge of a release/hotfix into `develop` (the fix regresses next release).
- Branching a hotfix from `develop` (ships unreleased work) instead of from the production tag.
- Long-lived feature branches "because Git flow says so"; merging `develop` into features daily for weeks instead of integrating.
- Huge PRs mixing refactor, formatting and behaviour; commit messages like `fix`, `wip`, `changes`.
- Rebuilding the artefact per environment; deploying `:latest`; mutable image tags.
- Destructive migrations in the same release as the code change (rename/drop column while old pods still run).
- Secrets in the repo or as long-lived cloud keys in CI; third-party actions referenced by mutable tags; workflow files without code owners.
- Feature flags that are never removed, untested flag-off paths, prod flag flips without audit.
- Treating "Git flow" as a compliance requirement; a change board that rubber-stamps instead of automated controls.
- Using DORA metrics to rank teams or individuals; quoting only four metrics (the model has five since 2024).
- Saying "CI" when branches live for weeks and integrate once per release.

## Interview questions

**1. What is a commit, really?**
An immutable object containing the hash of a root tree (a full snapshot of the project), the parent commit
hash(es), author/committer and message. Its own hash covers all of that, so history is a hash chain: changing
anything in the past produces different hashes for everything after it. Diffs are computed, not stored.

**2. What is the difference between `reset --soft`, `--mixed` and `--hard`?**
All move the current branch to a target commit. `--soft` leaves index and working tree alone (changes appear
staged), `--mixed` also resets the index (changes become unstaged), `--hard` also overwrites the working tree,
discarding uncommitted changes, the only part that cannot be recovered from the reflog.

**3. Merge vs rebase: when do you use which?**
Rebase my own, unshared branch onto the latest base to keep history linear and resolve conflicts locally; then
force-push with lease. Merge (or squash-merge via PR) to land work on shared branches, and never rebase commits
others have built on. Git flow specifically uses `--no-ff` merges so features and releases remain visible units.

**4. When would you squash-merge and what do you lose?**
For short-lived PRs on trunk: `main` gets one commit per PR, with the PR title as a Conventional Commit, and each
PR reverts cleanly. You lose fine-grained commits on the main line (bisect resolution is per PR), and the branch is
no longer an ancestor of `main`, so you should not keep working on it afterwards.

**5. A bad commit reached `main` and was deployed. How do you undo it?**
`git revert <sha>` (or `-m 1` for a merge commit) through a normal PR, which keeps history and the audit trail and
needs no force push. Operationally, the faster lever may be a feature flag off or a rollback of the deployment;
the revert then makes Git match reality. If the reverted feature returns later, revert the revert first.

**6. You ran `git reset --hard` and lost commits. Now what?**
`git reflog` shows every position of HEAD; find the commit and `git reset --hard HEAD@{n}` or create a branch at it.
Reflog entries are local and expire (around 90 days for reachable, 30 for unreachable by default), and they do not
cover changes that were never committed or stashed.

**7. What does `--force-with-lease` protect against, and what is its weakness?**
It refuses to overwrite the remote branch if it no longer points where my remote-tracking ref says, so I cannot
silently delete a teammate's pushed commits. Weakness: any fetch updates the tracking ref and re-arms the lease
without me having integrated the new commits; use an explicit expected SHA or `--force-if-includes`.

**8. How does `git bisect` work and what makes it effective?**
Binary search over history between a known good and a known bad commit; each step halves the range, so about
log2(n) builds. `git bisect run <script>` automates it with exit codes (0 good, 125 skip, other non-zero bad).
It works when commits are small and individually green, another argument for small, tested commits.

**9. Walk me through Git flow.**
`main` holds released code, tagged per version; `develop` integrates the next release. Features branch from and merge
back to develop. A release branch is cut from develop for version bump and fixes only, then merged into main (tagged)
and back into develop. Hotfixes branch from the production tag, merge into main (tagged) and into develop or the open
release branch. All with `--no-ff`. Its value is parallel stabilisation and versioned releases; its cost is long-lived
divergence and slow lead time.

**10. Why branch a hotfix from `main` and not from `develop`?**
`develop` contains unreleased features. A hotfix must change only the broken behaviour relative to what is in
production, so it starts from the production tag, gets a patch version, and is merged back so the fix is not lost.

**11. Which branching model would you choose for our services and why?**
Trunk-based or GitHub flow with short-lived branches, required reviews and checks, flags for unfinished work, one
immutable artefact promoted through environments and progressive delivery. Daily integration keeps changes small,
which is what improves both speed and stability. Release branches or Git flow where the product ships versions: the
mobile app with store review, client-installed software, releases needing frozen-candidate sign-off. Compliance needs
controls and evidence, not a particular model.

**12. How do you keep PRs small when a feature takes three weeks?**
Slice vertically and merge continuously behind a feature flag; separate refactors from behaviour; use
expand/contract for schemas and APIs; branch by abstraction for replacing a component; stack dependent PRs.

**13. What belongs in a CI pipeline for a Spring Boot service, and in what order?**
Compile and unit tests first (fastest feedback), then in parallel static analysis/SAST, integration tests with
Testcontainers and contract tests, dependency/secret scans; then build one image tagged by SHA, with SBOM and signature;
deploy to dev and staging with smoke tests; production behind an approval with a canary and automatic rollback.

**14. Why "build once, promote"? How do you implement it?**
So production runs exactly the bits that were tested; rebuilding can pick up different dependencies or base images.
Tag images by commit SHA, enable tag immutability, deploy by digest, inject config at runtime, and record promotions
(e.g. add a version tag to the existing manifest) instead of rebuilding.

**15. How do you deploy a database change without downtime?**
Expand/contract: add the new structure in a backward-compatible way, deploy code that writes both and reads with
fallback, backfill in batches, switch reads, and drop the old structure in a later release. Migrations run (Flyway)
before the new pods start, and must work with the previous app version still running; that also keeps code rollback safe.

**16. Rolling vs blue/green vs canary?**
Rolling replaces instances in batches: cheap, default, but mixed versions and slower rollback. Blue/green stands up a full
new environment and switches traffic: instant switch-back, double capacity. Canary sends a small percentage of traffic to
the new version and widens it while metrics stay healthy: smallest blast radius, needs good observability and traffic
splitting. For order placement I would canary with automated analysis of error rate, latency and rejection rate.

**17. Rollback or roll forward?**
Roll back (or flag off) when the deploy clearly caused the problem and the previous version is compatible with current
schema and data; it restores service fastest. Roll forward when rollback is unsafe (irreversible migration, new event
format already consumed) or the fix is trivial and the pipeline is fast. Decide the path before deploying.

**18. How do feature flags help, and what do they cost?**
They decouple deploy from release: merge unfinished work to trunk, release gradually per country or account, run
experiments, and kill a misbehaving path in seconds. Costs: more code paths to test, stale flags as debt, an extra runtime
dependency (needs safe defaults), and in a regulated firm a flag flip is a production change requiring approval and audit.

**19. How do you satisfy change-management requirements in a regulated firm without slowing down?**
Encode controls in the platform: tickets linked to PRs, required reviews by code owners with no self-approval, required
checks, promotion only of tested artefacts, production approval by an authorised person who is not the author, OIDC roles
per environment, and full traceability commit -> image -> deployment. Standard changes flow automatically; emergency
changes use a break-glass path with retrospective review. Evidence is generated by the pipeline for every change.

**20. What are the DORA metrics?**
Five since the 2024 report: change lead time, deployment frequency and failed deployment recovery time (throughput), and
change fail rate and deployment rework rate (instability). The research shows throughput and stability move together;
small batches improve both. Use them per team for trends, not as targets to rank people.

## Explain it in 60 seconds

"Git is a content-addressed store of snapshots. Commits are immutable, branches are just pointers, and the reflog
lets me recover almost any local mistake. So I rewrite history only on my own branches, and on shared branches I
undo with revert. Git flow, with develop, feature, release and hotfix branches, works for products that ship
versions, like a mobile app going through store review or a release that needs formal sign-off. For backend
services I prefer trunk-based or GitHub flow: small PRs merged daily, unfinished work behind feature flags, and
every merge producing one immutable image that we promote by digest from dev to staging to production. Production
gets a canary and a rollback plan decided in advance, migrations follow expand/contract, and flags let us release
per country separately from deploying. In a regulated firm the controls live in the pipeline: code owners, no
self-approval, required checks, a production approval by someone other than the author, and full traceability from
commit to running pod. We track the five DORA metrics to check that all of this actually makes us faster and more stable."
