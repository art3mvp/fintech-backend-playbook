# Collaboration: PRs, review, ownership, conventions, versioning, repo layout

Back to [README](README.md). Snippets: [PR template](snippets/order-service/.github/pull_request_template.md),
[CODEOWNERS](snippets/order-service/.github/CODEOWNERS),
[commit examples](snippets/docs/commit-message-examples.md),
[branch protection checklist](snippets/docs/branch-protection-checklist.md).

## 1. Small pull requests

Why small (say these, not "because it's best practice"):

- **Review quality drops with size.** Reviewers find problems in a 200-line diff and skim a 2,000-line one.
  Big PRs get rubber-stamped, which defeats four-eyes.
- **Less time unintegrated** = fewer conflicts and earlier feedback from CI and production.
- **Smaller blast radius and easy revert.** One PR = one behaviour change = one revert.
- **Faster flow.** Small PRs get reviewed within hours; large ones wait for "a quiet afternoon".

How to keep them small:

- Separate **refactoring** (no behaviour change) from **behaviour change**: two PRs, each easy to verify.
- **Vertical slices** behind a feature flag: validation rule first, then the API field, then the UI toggle.
- **Expand/contract** for schema and API changes: add the new column/field (PR 1), write both (PR 2),
  switch reads (PR 3), remove the old (PR 4).
- **Stacked PRs** when one piece depends on another (`git rebase --update-refs` keeps the stack in sync).
- Generated code, formatting and dependency bumps go in their own PRs.

## 2. The PR description

The description is for the reviewer **and** for whoever runs `git blame` in two years (or the auditor
sampling changes). The template in [`pull_request_template.md`](snippets/order-service/.github/pull_request_template.md)
asks for: what and why (with the ticket), how it works and where to start reading, **risk** (money,
order state transitions, event schemas, REST contracts, migrations, config), **release plan** (flag, rollback,
affected countries/currencies), and **testing evidence**. Screenshots or sample requests/responses for API changes.

## 3. Code review etiquette

### As the author

- Review your own diff first; remove debug code; make CI green before asking.
- Keep the PR focused; say explicitly what is out of scope ("follow-up: ORD-160").
- Point to the risky parts yourself ("please look hard at `PositionCalculator` rounding").
- Respond to every comment: fix, or explain and let the reviewer resolve. Push fixes as new commits
  (`--fixup`) during review so reviewers can see what changed; squash at merge time.
- Do not take comments personally; do not merge around an unresolved objection.

### As the reviewer

- Respond quickly (same day; within hours for small PRs). Review latency is lead time.
- Review in priority order: **correctness and safety** (money math, idempotency, concurrency, error paths,
  security, PII in logs) > **design** (boundaries, contracts, backward compatibility) > tests > readability > style.
  Style belongs to formatters and linters, not humans.
- Make the severity explicit: "blocking:", "suggestion:", "nit:", "question:". Ask questions instead of
  issuing orders ("what happens if the fill arrives before the ack?").
- Comment on the code, not the person. Praise good things too; it tells the author what to keep doing.
- Approve when it is **good enough and safe**, not when it is how you would have written it.
- If a thread goes back and forth three times, talk (call/pair) and write the outcome in the PR.

## 4. CODEOWNERS

[`CODEOWNERS`](snippets/order-service/.github/CODEOWNERS) maps paths to owning teams. Owners are auto-requested
as reviewers; with "require review from code owners" in branch protection their approval becomes mandatory.

- The **last matching pattern wins**: general rule first, specific ones after.
- Use **teams**, not individuals (holidays, leavers).
- Protect the control files themselves: `.github/workflows/` and `CODEOWNERS` owned by platform + security,
  otherwise anyone can weaken the pipeline in the same PR that sneaks in a change.
- Don't over-own: if every PR needs five teams, people batch changes to avoid the overhead, and you get the
  opposite of small PRs.

## 5. Branch protection

See the [checklist](snippets/docs/branch-protection-checklist.md). The essentials: PR required, approvals
(including code owners and the most recent push), stale approvals dismissed, required status checks on the
up-to-date merge result (merge queue), no force pushes or deletions, protected tags, minimal bypass. Each rule
closes a specific gap; be ready to say which.

## 6. Commit messages: Conventional Commits

`type(scope)!: description` + body + footers. Machine-readable **and** human-readable:

- Generate changelogs and decide the next **semantic version** automatically (`fix` -> patch,
  `feat` -> minor, `!`/`BREAKING CHANGE` -> major).
- Make `git log` scannable and make reverts and cherry-picks precise.
- With squash merges, enforce it on **PR titles**; that is what lands on `main`.

Examples (good and bad): [`commit-message-examples.md`](snippets/docs/commit-message-examples.md).
A good message explains **why**: the diff already shows what changed.

## 7. Semantic versioning (SemVer 2.0.0)

`MAJOR.MINOR.PATCH`, defined relative to a **public API**:

| Bump | When | order-service example |
|---|---|---|
| MAJOR | incompatible change | remove `limitPrice` as a number from the REST response; change `orders.v1` field type |
| MINOR | backward-compatible functionality | new optional `timeInForce` field; new endpoint |
| PATCH | backward-compatible bug fix | fix rounding of fees |

Pre-releases: `1.4.0-rc.1` (lower precedence than `1.4.0`); build metadata `1.4.0+git.1a2b3c4` (ignored for precedence).
`0.y.z` means "anything may change".

Nuance worth saying: for a **deployed service**, consumers do not pick a version of your jar; they call
your API and read your events. So the version that matters for compatibility is the **contract** version
(`/api/v1`, `orders.v1`, schema registry compatibility rules), and the service build version is mostly for
traceability (which artefact is running). Many service teams therefore use SemVer for libraries and
contracts and a simpler build identifier (date + short SHA, or SemVer driven by commit types) for the
service itself. Whatever you pick, a version must map to exactly one immutable artefact.

## 8. Changelogs

- Written for **consumers** (other teams, support, auditors), not a dump of commits.
- Keep an `Unreleased` section; group by Added / Changed / Deprecated / Removed / Fixed / Security; newest first;
  date each release; link to the diff between tags.
- Generate the draft from Conventional Commits or PR labels (GitHub release notes,
  [`.github/release.yml`](snippets/order-service/.github/release.yml); release-please; semantic-release), then
  edit for humans. Breaking changes and migrations need prose, not a commit subject.
- In regulated contexts the changelog + tag + PR links + pipeline run form part of the release record.

## 9. Monorepo vs polyrepo

| | Monorepo (all Acme Invest services in one repo) | Polyrepo (one repo per service) |
|---|---|---|
| Cross-service change | one atomic PR (e.g. change `Money` and every user) | several PRs, coordinated releases |
| Shared code | direct source dependency, always latest | versioned libraries, upgrade lag, diamond dependencies |
| Tooling/consistency | one build config, one CI standard, easy repo-wide refactors | each repo drifts unless templated |
| CI cost | needs affected-target detection (Gradle/Bazel/Nx-style) or CI gets slow | naturally scoped and fast |
| Ownership/permissions | via CODEOWNERS and path rules | via repo permissions, simpler |
| Coupling risk | easy to create hidden coupling between services | boundaries enforced by versioned contracts |
| Release independence | must be built in (per-service pipelines and versions) | default |

Fit: monorepo when a group owns many closely related services and invests in build tooling; polyrepo when
teams are autonomous and services release independently. Microservices are about **independent
deployability**, which is a pipeline property: either layout can provide it or destroy it. A common
middle ground: one repo per bounded context/team, plus versioned shared contract packages (Avro/OpenAPI).
