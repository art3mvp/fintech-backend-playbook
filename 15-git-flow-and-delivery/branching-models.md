# Branching models compared: Git flow, GitHub flow, GitLab flow, trunk-based

Back to [README](README.md). Runnable cycle: [`snippets/scripts/gitflow-cycle.sh`](snippets/scripts/gitflow-cycle.sh).

A branching model is an answer to three questions: **where does integration happen, how long can work
stay unintegrated, and how is "what is in production" represented in Git?** Every model trades
integration speed against release control. Judge each one by those questions, not by fashion.

## 1. Git flow

Published in 2010 for software shipped as **versions** (several releases in the field, release dates,
stabilisation periods). Two permanent branches and three kinds of temporary ones:

| Branch | Branches from | Merges into | Lifetime | Purpose |
|---|---|---|---|---|
| `main` | - | - | permanent | Released code only; every merge commit is tagged `vX.Y.Z` |
| `develop` | `main` (once) | - | permanent | Integration of finished features for the next release |
| `feature/*` | `develop` | `develop` | days to weeks | One feature or ticket |
| `release/X.Y.Z` | `develop` | `main` **and** `develop` | days | Stabilise a release: version bump, fixes, notes; no new features |
| `hotfix/X.Y.Z` | `main` (the tag) | `main` **and** `develop` (or the open release branch) | hours | Urgent production fix that cannot wait for the next release |

All merges into `main` and `develop` are `--no-ff`, so each feature/release/hotfix remains a visible unit.
The `git flow` CLI extension (`git flow feature start/finish`, etc.) automates exactly the steps below;
know the plain Git commands, because interviewers ask what the extension does.

### 1.1 Feature

```mermaid
gitGraph
  commit id: "v1.0.0" tag: "v1.0.0"
  branch develop
  commit id: "config: JSON logs"
  branch "feature/ORD-142-price-band"
  commit id: "feat: price band"
  commit id: "test: band edges"
  checkout develop
  commit id: "other feature merged"
  checkout "feature/ORD-142-price-band"
  merge develop id: "sync develop (or rebase)"
  checkout develop
  merge "feature/ORD-142-price-band" id: "Merge feature ORD-142"
```

```bash
git switch -c feature/ORD-142-price-band origin/develop
# ... commits, push, PR into develop, CI green, review approved ...
git fetch && git rebase origin/develop && git push --force-with-lease    # keep it current (own branch)
# merge via the PR button configured as "merge commit", or by hand:
git switch develop && git merge --no-ff feature/ORD-142-price-band
git push origin develop && git push origin --delete feature/ORD-142-price-band
```

### 1.2 Release

```mermaid
gitGraph
  commit id: "v1.0.0" tag: "v1.0.0"
  branch develop
  commit id: "Merge feature ORD-142"
  commit id: "Merge feature ORD-150"
  branch "release/1.1.0"
  commit id: "bump 1.1.0"
  commit id: "fix: null limit price"
  checkout develop
  commit id: "next-release work"
  checkout main
  merge "release/1.1.0" id: "Release 1.1.0" tag: "v1.1.0"
  checkout develop
  merge "release/1.1.0" id: "back-merge 1.1.0"
```

```bash
git switch -c release/1.1.0 origin/develop
./mvnw versions:set -DnewVersion=1.1.0 -DgenerateBackupPoms=false && git commit -am "chore(release): bump version to 1.1.0"
git push -u origin release/1.1.0          # CI builds the release candidate image, deploys to staging/UAT
# only fixes land here (via PRs into release/1.1.0); develop keeps moving for the NEXT release
git switch main    && git merge --no-ff release/1.1.0 && git tag -a v1.1.0 -m "order-service 1.1.0"
git switch develop && git merge --no-ff release/1.1.0      # do not lose the release fixes
git push origin main develop --follow-tags && git push origin --delete release/1.1.0
```

Two things to point out:

- The **back-merge into develop** is mandatory; forgetting it means the release fixes regress in the
  next release. Automate it or make it part of the release checklist.
- The tag on `main` is a merge commit whose SHA differs from the tested release-branch tip. If you
  "build once, promote", verify that the merge commit's tree equals the tested tip's tree before
  promoting (see [`release.yml`](snippets/order-service/.github/workflows/release.yml)); otherwise you would
  ship an untested combination.

### 1.3 Hotfix

```mermaid
gitGraph
  commit id: "v1.1.0" tag: "v1.1.0"
  branch develop
  commit id: "feat: smart routing (unreleased)"
  checkout main
  branch "hotfix/1.1.1"
  commit id: "fix: BigDecimal compareTo"
  commit id: "bump 1.1.1"
  checkout main
  merge "hotfix/1.1.1" id: "Hotfix 1.1.1" tag: "v1.1.1"
  checkout develop
  merge "hotfix/1.1.1" id: "back-merge 1.1.1"
```

```bash
git switch -c hotfix/1.1.1 v1.1.0        # from what is in production, NOT from develop
# fix + regression test, bump version, PR, CI deploys to staging, verify
git switch main    && git merge --no-ff hotfix/1.1.1 && git tag -a v1.1.1 -m "order-service 1.1.1"
git switch develop && git merge --no-ff hotfix/1.1.1  # or into release/* if one is open
git push origin main develop --follow-tags
```

The point of the hotfix branch: production can be fixed **without shipping the unreleased work** sitting
on `develop`. The script verifies exactly that (`SmartRouter` never reaches `main`).

### 1.4 Git flow: honest assessment

Advantages
- Clear mapping "what is released" = `main` + tags; supports several versions in parallel (with
  `support/*` branches) and planned release dates.
- Stabilisation happens on the release branch while feature work continues on `develop`.
- Easy to explain to auditors and release managers; fits a change-advisory process with release windows.

Disadvantages
- **Long-lived divergence**: features live for weeks on branches, `develop` and `main` differ by a whole
  release, so integration problems surface late (merge hell, "works on my branch").
- **Many merges per change** (feature -> develop, release -> main, release -> develop, hotfix -> two places);
  forgotten back-merges are a classic source of regressions.
- Slow feedback from production; small changes queue behind the release train. Bad for DORA metrics:
  lead time is days-to-weeks by construction.
- The tested commit and the tagged commit differ (see above), which complicates artefact promotion.
- Its own author later added a note saying that for continuously delivered software (web apps, services)
  a simpler flow such as GitHub flow is the better default, and Git flow suits explicitly versioned software.

## 2. GitHub flow

One rule: **`main` is always deployable.** Branch from `main`, open a PR early, CI + review, deploy, merge.
(Some teams deploy the branch to production *before* merging, so a problem is rolled back by redeploying
`main`; most deploy right after merge.)

```mermaid
gitGraph
  commit id: "v41"
  branch "feat/ORD-142"
  commit id: "price band"
  commit id: "review fixes"
  checkout main
  merge "feat/ORD-142" id: "PR #812 -> deploy"
  branch "fix/PORT-311"
  commit id: "compareTo"
  checkout main
  merge "fix/PORT-311" id: "PR #815 -> deploy"
```

- Plus: simple, fast feedback, one long-lived branch, fits continuous deployment of a web service.
- Minus: no built-in place for stabilisation or for supporting older versions; assumes strong CI, automated
  deployment and quick rollback. Without feature flags, unfinished work must wait on its branch.

## 3. GitLab flow

GitHub flow plus a way to represent **environments or versions** as branches:

- **Environment branches**: `main` -> `pre-production` -> `production`. Promotion = merging `main` into
  `pre-production`, then into `production`. A deploy is a merge, so Git shows what runs where.
- **Release branches** for versioned software: `2-3-stable`, `2-4-stable`; fixes land on `main` first
  ("upstream first") and are cherry-picked down.

Plus: explicit, auditable promotion; fits teams that need a gate between environments without full Git
flow. Minus: environment branches mean *rebuilding* per branch unless you are careful (violates build
once, promote many); they can drift if someone commits directly to `production`. Modern practice
prefers promoting an immutable artefact through environments in the pipeline, keeping Git for code only.

## 4. Trunk-based development (TBD)

Everyone integrates into one branch (`main`/trunk) **at least daily**, via very short-lived branches
(hours, a day or two) and small PRs, or directly with pair programming. Unfinished work is merged but
hidden by **feature flags** or **branch by abstraction** (introduce an interface, build the new
implementation behind it, switch over, delete the old one). Releases are cut from trunk; if release
branches exist they are created at release time, receive only cherry-picked fixes (fix on trunk first),
and are never merged back.

```mermaid
gitGraph
  commit id: "a"
  branch "pr/ORD-142"
  commit id: "band (flag off)"
  checkout main
  merge "pr/ORD-142" id: "b"
  commit id: "c"
  branch "pr/ORD-143"
  commit id: "band UI (flag off)"
  checkout main
  merge "pr/ORD-143" id: "d"
  commit id: "flag on 10% ES" type: HIGHLIGHT
  branch "release/2026.12"
  commit id: "cherry-pick fix" type: REVERSE
  checkout main
  commit id: "e"
```

- Plus: continuous integration in the literal sense, conflicts stay tiny, fastest lead time, the
  DORA research associates it with higher delivery performance, and it pairs naturally with
  continuous deployment of backend services.
- Minus: requires discipline and investment: fast reliable CI (minutes), good automated tests, feature-flag
  tooling and cleanup, reviewers who respond within hours, and production observability. Without them,
  trunk is often red and everyone is blocked.

## 5. Side-by-side

| | Git flow | GitHub flow | GitLab flow | Trunk-based |
|---|---|---|---|---|
| Long-lived branches | `main`, `develop` (+ release/hotfix) | `main` | `main` + env or version branches | `main` (+ short release branches) |
| Branch lifetime | weeks | days | days | hours to 1-2 days |
| Unfinished work | stays on feature branch | stays on branch | stays on branch | merged, behind flags |
| Release unit | versioned release | every merge | promotion merge / version | every merge or cut from trunk |
| Parallel versions | yes | no | yes (release branches) | via release branches |
| Lead time | long | short | medium | shortest |
| Needs strong CI/flags | moderate | high | moderate | very high |
| Typical fit | packaged/on-prem software, mobile apps, scheduled regulated releases | web apps/services with CD | services with explicit env gates; versioned products | high-performing service teams with CD |

## 6. When each fits

- **Continuously deployed backend services** (order-service, portfolio-service on AWS): trunk-based or
  GitHub flow, small PRs, feature flags, immutable artefacts promoted through environments, canary deploys.
  Git flow adds waiting without adding safety here, because you can roll back or flag off in minutes.
- **Mobile apps** (the Acme Invest iOS/Android app): you cannot hotfix instantly; store review takes time,
  users run old versions for months, and the binary must be frozen for QA. Release branches (Git flow,
  or trunk-based with a release branch per release train) fit well, plus remote config/flags so features
  can be switched on server-side after the binary ships, and a backend that stays compatible with older app versions.
- **Regulated, scheduled releases** (e.g. a quarterly release of a client-reporting component that must
  pass UAT and formal sign-off): release branches give a stable candidate to test and sign. But note
  regulation requires *controls and evidence* (review, testing, approval, traceability, segregation of
  duties), not a particular branching model. Those controls can be automated in a trunk-based pipeline.
- **Libraries / SDKs with several supported major versions**: release/support branches per major version,
  fixes upstream first, cherry-pick down.

## 7. "Which would you choose and why?" (model answer)

> "For backend services like an order or portfolio service I'd choose trunk-based development, or GitHub flow
> with very short-lived branches: small PRs into `main`, required reviews and checks, and every merge produces
> one immutable artefact that we promote dev -> staging -> prod. Incomplete features go in behind flags, so
> deploying isn't the same as releasing, and risky changes go out as canaries we can roll back quickly. Reason:
> integration happens daily, so conflicts and integration bugs stay small, and lead time and recovery time
> are short, which is what the DORA research links to both speed and stability.
>
> I'd pick Git flow, or at least release branches, when the product really ships *versions*: a mobile app that
> goes through store review, software installed at clients, or a release that needs a formal UAT sign-off on
> a frozen candidate. Even then I'd keep feature branches short and back-merge automatically.
>
> In a regulated firm I'd point out that the regulator cares about the controls (four-eyes review, tested and
> approved changes, segregation of duties, an audit trail), not about how many branches you have. We get those
> from branch protection, CODEOWNERS, required checks, environment approvals and pipeline logs, so we
> don't need a slow branching model for compliance. If the team already runs Git flow I wouldn't rip it out on day
> one. I'd shorten feature branches, add flags, and measure lead time, then move towards trunk-based if the metrics back it."

Key moves in that answer: it depends on **how the software is delivered**, it names the
**prerequisites**, it separates **compliance from branching**, and it is **pragmatic about migration**.
