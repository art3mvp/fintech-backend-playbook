# Commit message examples (Conventional Commits 1.0.0)

Format:

```
<type>(<optional scope>)<optional !>: <description in imperative mood, no trailing period>

<optional body: WHY, not how; wrap at ~72 chars>

<optional footers: BREAKING CHANGE: ..., Refs: ORD-123, Co-authored-by: ...>
```

- `type` drives automation: `fix` -> PATCH, `feat` -> MINOR, `!` or a `BREAKING CHANGE:` footer -> MAJOR.
  Other common types (`docs`, `test`, `refactor`, `perf`, `build`, `ci`, `chore`, `revert`) do not bump
  the version by themselves; they come from the widely used Angular-style convention, not from the spec's core.
- `scope` = the area of the service (`order`, `routing`, `fees`, `kafka`, `db`, `api`).
- Subject: imperative ("add", not "added"), about 50 chars, says what the commit does to the system.
- Body: the reason and the trade-off. The diff already shows the how.

## Good

```
feat(order): reject limit orders outside the daily price band

Limit prices more than 10% away from the reference price are almost always
fat-finger errors. Rejecting them at validation avoids routing orders that
the venue would reject anyway and protects clients from unintended fills.

The band is configurable per instrument class; default 10%.

Refs: ORD-142
```

```
fix(portfolio): compare Money amounts with compareTo, not equals

BigDecimal.equals is scale-sensitive: 10.0 and 10.00 are not equal, so a
position recalculated from fills was reported as changed and re-published
on positions.v1 on every price tick.

Refs: PORT-311
```

```
feat(api)!: return order amounts as Money objects instead of plain numbers

BREAKING CHANGE: GET /api/v1/orders/{id} now returns
"limitPrice": {"amount": "101.25", "currency": "EUR"} instead of
"limitPrice": 101.25. Clients must read the currency explicitly.
Version 1 of the field remains available on /api/v1 until 2027-06-30;
this change ships as /api/v2.
```

```
perf(pricing): cache FX rates for 1s per currency pair

Valuation of a 300-position portfolio made 300 FX lookups per request.
A 1s cache keeps the rate fresh enough for display (trading uses the
uncached path) and cuts p99 valuation latency in load tests.
```

```
revert: feat(routing): enable smart routing for NL accounts

This reverts commit 3f2c9a1. Venue rejected 4% of orders with an
unsupported time-in-force; re-enable after EXEC-88 is fixed.
```

```
build(deps): bump spring-boot from 3.x.y to 3.x.z

Patch release with a fix for <CVE id>; no API changes.
```

```
chore(release): bump version to 1.4.0
```

## Bad, and why

| Message | Problem |
|---|---|
| `fix` | Says nothing. Useless in `git log`, `blame` and release notes. |
| `WIP` / `more changes` / `address review comments` | Private history; squash or `fixup!` it before merge. |
| `Fixed the bug where orders failed` | Past tense, no scope, no cause, which bug? |
| `feat: add validator, fix fee rounding, update README` | Three changes in one commit: cannot revert or cherry-pick one of them. |
| `fix(order): ORD-142` | A ticket number is not a description; tickets move, history stays. |
| `feat: big refactor of everything` | Refactors are `refactor:` and should not change behaviour; if they do, split them. |

## Tips

- `git commit --fixup=<sha>` while addressing review, then `git rebase -i --autosquash` before merge.
- With squash merges, the **PR title** becomes the commit subject on `main`: enforce the convention
  on PR titles (a CI check) instead of on every intermediate commit.
- Enforce locally with a `commit-msg` hook (e.g. commitlint) and in CI; hooks alone are optional for the
  developer and can be skipped with `--no-verify`.
