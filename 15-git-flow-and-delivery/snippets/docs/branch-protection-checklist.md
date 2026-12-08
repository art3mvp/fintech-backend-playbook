# Branch protection checklist (order-service)

Configure as a GitHub **ruleset** (preferred over classic branch protection: several can stack,
they can target many branches/repos by pattern, and an org can enforce them centrally) or as
the equivalent on GitLab/Bitbucket. Names below follow GitHub's terms; check the current UI
because options and plan availability change.

## Targets

| Branch pattern | Model | Why it is protected |
|---|---|---|
| `main` | all | Production history; every commit is (or will be) deployed/tagged |
| `develop` | Git flow | Integration branch every feature lands on |
| `release/**`, `hotfix/**` | Git flow | Release candidates under test; only fixes allowed |
| tags `v*` | all | A version tag must never move or disappear |

## Rules for `main` (and `develop`, `release/**`)

- [ ] **Require a pull request before merging** (no direct pushes, including admins)
  - [ ] Required approvals: **1** for normal repos, **2** for money-moving code paths
  - [ ] **Dismiss stale approvals** when new commits are pushed
  - [ ] **Require review from Code Owners** (see `.github/CODEOWNERS`)
  - [ ] **Require approval of the most recent reviewable push** (the last pusher cannot be the only approver: four-eyes)
  - [ ] **Require conversation resolution** before merging
- [ ] **Require status checks to pass**: `Build and test`, `SAST (CodeQL)`, `Dependency scan`, PR-title lint
  - [ ] Require branches to be **up to date** before merging, or better, use a **merge queue** so
        busy branches do not need endless rebases while still testing the exact merge result
- [ ] **Block force pushes**
- [ ] **Restrict deletions**
- [ ] **Require linear history** if the team squash- or rebase-merges (not for Git flow's `--no-ff` merges into `main`)
- [ ] **Require signed commits** if the organisation mandates provenance (decide the key type and how CI signs)
- [ ] **Allowed merge methods**: pick one per branch and disable the others (e.g. squash only into `develop`)
- [ ] **Bypass list**: empty, or a break-glass role whose use alerts and is reviewed afterwards

## Rules for tags `v*`

- [ ] Restrict creation to the release role / release automation
- [ ] **Block updates and deletions** (tags are immutable)
- [ ] Release workflow verifies the tag is annotated, on `main`, and matches `pom.xml`

## Repository settings that go with it

- [ ] Default branch = `develop` (Git flow) or `main` (trunk/GitHub flow)
- [ ] Automatically delete head branches after merge
- [ ] Secret scanning + **push protection** on
- [ ] Dependabot / Renovate for dependencies **and** for GitHub Actions versions (pinned to SHAs)
- [ ] Actions: default `GITHUB_TOKEN` permissions = read-only; workflows request more per job
- [ ] Actions from forks: require approval to run; never expose secrets to `pull_request_target` on untrusted code
- [ ] Environments: `production` with required reviewers, prevent self-review, deployment refs limited to `v*` tags
- [ ] Changes to rulesets and environments are themselves audited (audit log export to the SIEM)

## Why each rule exists (be ready to say this)

- PR + approvals + code owners = **four-eyes** and knowledge sharing; regulators call the first part
  "segregation of duties": the author cannot approve and ship alone.
- Dismiss stale approvals + most-recent-push approval close the "approve, then push something else" gap.
- Required checks make the pipeline the gate, not a suggestion. Up-to-date/merge queue makes the checks
  run on what will actually land, not on an old base.
- No force push / no deletion protect shared history and audit evidence.
