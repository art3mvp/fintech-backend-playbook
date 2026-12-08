<!--
PR title = the squash-commit subject, in Conventional Commits form:
  feat(order): reject limit orders outside the daily price band
Keep the PR small (aim for < ~400 changed lines of real code). Split refactors from behaviour changes.
-->

## What and why
<!-- One paragraph: the problem, the business reason, and the approach. Link the ticket. -->
Ticket: ORD-___

## How it works
<!-- The 2-3 things a reviewer must understand. Point to the key files/classes to read first. -->

## Risk and blast radius
- [ ] Touches money / order state transitions / position calculation (needs a second reviewer from `@acme-invest/trading-core`)
- [ ] Changes a Kafka event schema (`orders.v1`, `executions.v1`, ...) - backward compatible? consumers checked?
- [ ] Changes a REST contract - backward compatible? versioned?
- [ ] Database migration - expand/contract safe? runs while old version is still live?
- [ ] New/changed config or secret - present in every environment?

## Release plan
- Feature flag: `none` | `flag-name` (default OFF in prod)
- Rollback: <!-- revert + redeploy? flag off? does the migration need a follow-up? -->
- Countries / currencies affected:

## Testing
- [ ] Unit tests
- [ ] Integration tests (Testcontainers: Postgres / Kafka)
- [ ] Contract tests updated
- [ ] Manually verified in `dev` (describe):

## Checklist
- [ ] No secrets, PII or account numbers in code, logs or test data
- [ ] Logs/metrics added for the new path (what alert would catch a failure?)
- [ ] Docs / ADR / runbook updated if behaviour or operations changed
