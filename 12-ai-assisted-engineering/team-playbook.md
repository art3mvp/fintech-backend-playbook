# Guiding peers: a team playbook for AI-assisted development

Back to [README](README.md).

The goal of guiding peers is not "everyone uses AI more". It is "the team ships safer changes faster, and everyone can still explain and own their code".

## 1. One-page onboarding guide (copy, adapt, keep in the repo)

**AI-assisted development at Acme Invest - order team**

1. **Tools**: use only the approved tools listed on the internal AI page, signed in with your company account. No personal accounts, no public chat for company code.
2. **Data**: no customer data, production extracts, secrets or market-sensitive information in prompts. Reproduce bugs with synthetic data. When unsure, ask before pasting.
3. **Repo setup**: `AGENTS.md` (+ `CLAUDE.md` importing it), skills in `.claude/skills/`, hooks in `.claude/hooks/`, prompt templates in `docs/prompts/`. These are shared team assets: improve them through PRs, not private copies.
4. **The loop** for anything non-trivial:
   1. Write or refine the spec / ticket (goal, criteria, out of scope).
   2. Ask for a plan; review it.
   3. Tests first; check they fail.
   4. Implement in small steps; compile and test after each.
   5. Verify: read the whole diff, run `./mvnw verify`, check the review checklist.
   6. Open a PR with the AI section filled in honestly.
5. **You own it**: if you cannot explain a line, you do not merge it. Reviewers will ask.
6. **Restart** the session when it goes in circles; write a short handover note first.
7. **Permissions**: never use bypass modes on your laptop. Never give an agent production credentials.
8. **Stuck or worried?** Ask in the team channel. Sharing a failure ("it did X wrong") is as valuable as sharing a trick.

## 2. Teaching approach

- **Pair on real tickets**, not demos. Show plan-first, show stopping the agent when it drifts, show reading the diff, show the checklist catching something.
- **Start with low-risk work**: tests for existing code, documentation, refactorings with good coverage, internal tooling. Move to money/concurrency paths after the verification habit is solid.
- **Review the first few AI-assisted PRs** of each person with the checklist, and discuss the findings without blame.
- **Make juniors explain**: ask them to walk through the change without the tool open. This protects their learning; the risk with juniors is not bad code, it is not building the skills to recognise bad code.
- **Collect team learnings** as changes to shared assets: a repeated agent mistake becomes an `AGENTS.md` line, a hook, or a skill update in a PR.

## 3. PR template section for AI-assisted changes

Full template: [`snippets/order-service/.github/pull_request_template.md`](snippets/order-service/.github/pull_request_template.md). The AI part:

```markdown
## AI assistance
- [ ] No AI assistance
- [ ] AI-assisted. Tool(s): <approved tool name>
  - What the AI did: <e.g. drafted implementation of X, generated tests for Y>
  - What I changed or rejected: <...>

## Verification (required if AI-assisted)
- [ ] I can explain every line of this diff
- [ ] New/changed tests fail without the change (I checked)
- [ ] Reviewed against the AI-generated code checklist (money, idempotency, concurrency, injection/authz, error handling, logging of personal data)
- [ ] No new dependencies, or each new dependency is approved and in the internal registry
- [ ] No customer data, secrets or production identifiers were used in prompts or fixtures
```

Why: it makes verification explicit and auditable, it reminds the author at the moment it matters, and it gives the reviewer a place to start. Keep it short; long checklists get ticked without reading.

## 4. Measuring impact honestly

### What to measure

- **DORA software delivery metrics**, per service, trend over time (as defined by the DORA research program at dora.dev): change lead time, deployment frequency, failed deployment recovery time, change fail rate, deployment rework rate. If AI assistance helps, lead time and frequency should improve **without** change fail rate or rework rate getting worse.
- **Review health**: PR size, time to first review, review rounds, reverted PRs.
- **Quality**: escaped defects, incidents linked to changes, mutation score on changed code, security findings in CI.
- **Developer experience**: short periodic survey (cognitive load, confidence in changes, time on toil).
- **Cost**: spend per team relative to the outcomes above.

### What not to measure (or not as a target)

- Lines of code, number of PRs, "% of code written by AI", suggestion acceptance rate. They are easy to inflate, they reward large diffs, and they say nothing about value or risk.
- Per-person productivity league tables from tool telemetry. They destroy trust and invite gaming.
- DORA's own guidance applies: do not turn metrics into targets, do not use one metric alone, do not compare unlike teams, and do not use compliance as a reason not to improve.

### How to run it

Pick one or two services, record a baseline, introduce one change at a time (e.g. shared `AGENTS.md` + hooks, then skills), look at trends over a quarter, and discuss them in retros. Be ready to report "no measurable improvement" honestly; that is useful information.

## 5. Common failure patterns in teams

| Pattern | Symptom | Countermeasure |
| --- | --- | --- |
| Rubber-stamp review | Large AI PRs approved in minutes | PR size limits, checklist in template, reviewer asks "walk me through it" |
| Review bottleneck | Authors produce 3x more PRs, reviewers drown | Smaller PRs, stacked changes, AI pre-review for trivia, WIP limits |
| Skill atrophy | Engineers cannot debug without the tool; juniors cannot explain their code | Pairing, explain-without-tool sessions, some no-AI katas, on-call readiness |
| Private prompt hoarding | Everyone has different tricks; quality varies wildly | Shared prompt templates, skills and instruction files in the repo |
| Instruction sprawl | 800-line `CLAUDE.md`, contradictory rules | Size budget, owner, periodic pruning, move procedures to skills |
| Rules only in prompts | "We told it not to touch migrations" - and it did | Hooks, permission rules, CI checks for anything that matters |
| Shadow tools | People use unapproved tools because the approved one is clunky | Make the approved path good; collect friction; escalate gaps |
| Data leaks by convenience | Production logs pasted into chat | Training, sanitising helpers, DLP, synthetic-data tooling |
| Test theatre | Coverage up, mutation score flat, bugs escape | Mutation testing on changed code, spec-based tests |
| Cost surprise | Monthly bill spikes from long sessions and parallel agents | Budgets, visibility per team, guidance on clearing context and model choice |
| Over-automation | Background agents opening many low-value PRs | Only well-specified tickets, owner per agent PR, close stale ones |

## 6. Guiding peers: talking points

- "Prompts are suggestions, hooks and CI are guarantees."
- "Give it a way to check itself: a fast test command."
- "Plan first: a wrong plan costs one message, a wrong implementation costs an afternoon."
- "Small diffs or no review."
- "If it touches money, state, retries or permissions, read it twice and test it for real."
- "You can paste code; you cannot paste customers."
- "You own what you merge."
