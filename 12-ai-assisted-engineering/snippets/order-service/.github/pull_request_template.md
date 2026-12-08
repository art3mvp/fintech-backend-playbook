## What and why
<!-- Ticket link, one-paragraph summary, and why this approach -->

## How it was tested
<!-- Tests added/changed, commands run, results. For SQL: EXPLAIN of new queries. -->

## Risk
- [ ] Touches money, order state, balances or positions
- [ ] Touches Kafka consumers/producers or event schemas
- [ ] Touches authN/authZ, input validation or logging
- [ ] Includes a DB migration (expand/contract step: ___ )
- Rollback plan: <!-- revert / forward fix / feature flag -->

## AI assistance
- [ ] No AI assistance
- [ ] AI-assisted. Tool(s) (approved tools only): ___
  - What the AI did: <!-- e.g. drafted implementation of X, generated tests for Y, wrote runbook draft -->
  - What I changed or rejected: <!-- be specific; "nothing" is a valid but notable answer -->

## Verification (required if AI-assisted)
- [ ] I can explain every line of this diff without the tool
- [ ] New/changed tests fail without the change (I checked)
- [ ] Reviewed against `docs/checklists/ai-generated-code-review.md`
- [ ] No new dependencies, or each one is approved and resolves from the internal registry
- [ ] No customer data, secrets or production identifiers were used in prompts, fixtures or logs
- [ ] Docs/ADR/runbook/API specs updated where behaviour changed

## Reviewer notes
<!-- Where should the reviewer look hardest? -->
