# Feature implementation (plan-first)

**Goal**: <outcome for whom, and why now> (ticket <ID>)

**Context** - read these first:
- <path/to/Class.java> - <why it matters>
- <docs/adr/NNNN-...md> - <decision that constrains this>
- Existing pattern to follow: <path/to/SimilarFeature.java>

**Business rules**:
- <rule 1, including edge cases and error responses>
- <rule 2>

**Constraints**:
- No change to <public API / event schema> except <...>
- No new dependencies. Follow AGENTS.md rules (money, idempotency, outbox, authz, logging).
- <performance / compatibility constraint>

**Acceptance tests** (write first, show me, then implement):
1. <given / when / then>
2. <boundary case>
3. <failure case -> expected status/error>
4. <retry / duplicate / concurrent case if state changes>

**Out of scope**: <adjacent things not to touch>

**Process**:
1. Explore and give me a plan: files to change, new types, migration (if any), test list, risks, open questions. Stop and wait for my OK.
2. Write the tests; run them; confirm they fail for the right reason.
3. Implement in small steps; after each step run `<fast test command>`.
4. Ask the `security-reviewer` subagent to review the diff; address blockers/majors.
5. Final message: summary, assumptions you made, deviations from the plan, the exact verification commands and their results, and a draft PR description using the template.
