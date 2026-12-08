# Prompting coding agents: task prompts that converge

Back to [README](README.md). Templates: [`snippets/prompts/`](snippets/prompts/).

A prompt to a coding agent is a ticket for a very fast contractor who has never seen your system, cannot ask a colleague, and will not tell you when it is guessing. Everything you leave out is filled with the most statistically likely answer, which is the average of public code, not your firm's conventions.

## 1. Anatomy of a good task prompt

| Part | Question it answers | Why it matters |
| --- | --- | --- |
| Goal and why | What outcome, for whom, why now? | The "why" lets the model make sensible trade-offs on things you did not specify |
| Context and pointers | Which files, classes, tickets, ADRs, topics? | Saves exploration tokens and prevents it from "finding" the wrong pattern |
| Constraints | What must not change? Compatibility, performance, security, style | Stops scope creep and silent API changes |
| Acceptance criteria | How do we know it is correct? Ideally as test cases | Gives the loop an objective stop condition |
| Out of scope | What should it not touch even if tempting? | Agents love to "improve" adjacent code |
| Output format | Plan? Diff? PR description? Summary table? | Lets you review fast |
| How to verify | Exact commands to run and what "green" means | Turns "I think it works" into evidence |

Short version to remember: **Goal, Context, Constraints, Criteria, Out of scope, Output, Verify.**

Not every prompt needs all seven at full length. A one-line rename does not need a spec. But the higher the risk (money, concurrency, data, security), the more of this you write.

## 2. Weak vs strong prompts

### 2.1 Implementing a feature

Weak:

> Add order cancellation to order-service.

What goes wrong: it invents a state machine, allows cancelling FILLED orders, forgets to release reserved cash, publishes no event, adds a new REST style that does not match the others, writes one happy-path test.

Strong:

> **Goal**: Let a client cancel an order that has not been fully executed, so customers can withdraw LIMIT orders that are sitting on the book (ticket INV-1423).
>
> **Context**: Order lifecycle is in `com.acme.invest.order.domain.OrderStatus` and transitions in `OrderStateMachine`. REST controllers follow `PlaceOrderController` (problem+json errors, `Idempotency-Key` header). Events are published via the outbox in `OrderEventPublisher` to `orders.v1`. Read `docs/adr/0004-order-state-machine.md` first.
>
> **Rules**: Cancellable states: NEW, VALIDATED, ROUTED, PARTIALLY_FILLED. FILLED, CANCELLED, REJECTED -> 409 with problem type `order-not-cancellable`. For ROUTED/PARTIALLY_FILLED we only request cancel from execution-service; the order becomes CANCELLED when execution-service confirms (`executions.v1` event `CancelConfirmed`). Cancelling twice with the same `Idempotency-Key` returns the same response.
>
> **Constraints**: no change to the `orders.v1` Avro schema except adding the new optional event type; no new dependencies; keep the existing controller style.
>
> **Acceptance tests** (write these first, show me, then implement): cancel NEW -> CANCELLED + `OrderCancelled` event; cancel FILLED -> 409; cancel PARTIALLY_FILLED -> CANCEL_REQUESTED and command sent; duplicate request with same key -> same 202 body, one command; concurrent cancel and fill -> no lost update (optimistic locking on `version`).
>
> **Out of scope**: portfolio-service cash release (separate ticket), UI.
>
> **Output**: first a plan (files to change, new types, test list). Wait for my OK. Then implement in small commits.
>
> **Verify**: `./mvnw -pl order-service verify` green; paste the test summary.

### 2.2 Writing tests

Weak:

> Write tests for `FeeCalculator`.

What goes wrong: it reads the implementation and writes tests that restate it (including its bugs), mocks `BigDecimal`-producing collaborators, asserts `isNotNull()`, and hits 100% line coverage with zero value.

Strong:

> Write unit tests for `com.acme.invest.order.fees.FeeCalculator` **from the specification, not from the implementation**: fee = max(0.10% of notional, minimum fee per currency: EUR 1.00, USD 1.00, GBP 1.00, CHF 1.00), rounded HALF_EVEN to the currency's minor units; notional = quantity x price in instrument currency.
> Cases: below and above minimum; exactly at threshold; JPY (0 decimals); very large quantity (no overflow, no precision loss); currency mismatch between price and minimum -> `IllegalArgumentException`; negative quantity rejected.
> Use JUnit 5 + AssertJ, `@ParameterizedTest` with `@CsvSource` for the table cases, compare money with `isEqualByComparingTo`. No mocks: the class is pure.
> Then run `./mvnw -pl order-service test -Dtest=FeeCalculatorTest` and `./mvnw -pl order-service org.pitest:pitest-maven:mutationCoverage -DtargetClasses=com.acme.invest.order.fees.*` and report surviving mutants.
> If a test fails because the implementation disagrees with the spec, do not change the test: stop and tell me.

The last line is the important one: you want the agent to surface spec/implementation disagreements, not quietly "fix" the test.

### 2.3 Debugging a production issue

Weak:

> Prod is broken, positions are wrong, fix it. [pastes 400 lines of production log with account IDs]

Two problems: it is a data-handling violation (customer identifiers in a prompt), and it invites a guess-and-patch.

Strong:

> **Symptom**: since release 2.14.0 (deployed 09:40 UTC), some positions in portfolio-service are higher than the sum of fills. Roughly 0.3% of accounts affected. Alert `PositionReconciliationMismatch` fired at 10:05.
>
> **Evidence (sanitised)**: the reconciliation job shows the same `executionId` applied twice for affected positions. Consumer lag spiked at 09:52 during a consumer-group rebalance (pod restart). Sample log lines with IDs replaced: `[...] Applied fill execId=EXEC-A qty=10 pos=POS-1` appears twice, 3s apart, on two different pods.
>
> **Code**: `com.acme.invest.portfolio.ExecutionEventConsumer`, `PositionService.applyFill`. 2.14.0 diff: `git diff v2.13.3..v2.14.0 -- portfolio-service/`.
>
> **Task**: do NOT write a fix yet. 1) Explain the most likely root cause with evidence from the code and the diff. 2) List alternative hypotheses and what would confirm or rule out each. 3) Propose a failing test that reproduces the issue (redelivery of the same record). 4) Propose the fix and the data-repair approach separately.
>
> **Constraints**: read-only; do not run anything against any environment.

Why it is strong: it separates diagnosis from fix (agents jump to patches), demands evidence, forces a reproducing test, and treats data repair as its own risky step. The logs were sanitised by the human before they entered the prompt.

### 2.4 Refactoring

Weak:

> Clean up `OrderService`, it is too big.

What goes wrong: a 1,500-line diff that renames things, changes behaviour in two edge cases, introduces three new interfaces, and is impossible to review.

Strong:

> Refactor `OrderService` (650 lines) by extracting validation into `OrderValidator` and pricing checks into `LimitPriceGuard`. **Pure refactoring: no behaviour change.**
> Before starting: run `./mvnw -pl order-service verify` and record the result; if characterization tests for `placeOrder` are missing for the paths listed in `docs/order-validation-rules.md`, add them first in a separate commit.
> Rules: keep public method signatures of `OrderService` unchanged; no new frameworks or patterns; one extraction per commit; each commit compiles and passes tests.
> Out of scope: renaming, formatting changes in untouched code, "improvements" to logic. If you see a bug, write it in a list at the end instead of fixing it.
> Output: list of commits with one-line descriptions, plus the list of suspected bugs.

### 2.5 Reviewing a PR

Weak:

> Review this PR.

You get "Looks good! Consider adding more comments."

Strong:

> Review PR #812 (`git diff main...feature/cancel-order`) as a senior reviewer for a regulated broker. You did not write this code; assume it may be wrong.
> Focus, in order: 1) correctness of order state transitions vs `docs/adr/0004`; 2) money handling (BigDecimal, scale, rounding, currency); 3) idempotency and concurrency (duplicate requests, concurrent fill and cancel, Kafka redelivery); 4) security (authz: can account A cancel account B's order? input validation, logging of personal data); 5) tests: do they fail without the change? do they assert outcomes?
> Ignore style that Spotless enforces.
> Output a table: severity (blocker/major/minor), file:line, problem, concrete failure scenario, suggested fix. Only include findings you can justify with a concrete scenario. If you find nothing serious, say so.

The "concrete failure scenario" requirement filters out vague, low-value comments and hallucinated issues.

### 2.6 Writing documentation

Weak:

> Write docs for portfolio-service.

You get a generic README that restates class names and invents features.

Strong:

> Write `docs/runbooks/position-reconciliation-mismatch.md` for the on-call engineer who gets alert `PositionReconciliationMismatch` at 3 a.m.
> Sources (use only these, cite file paths): alert rule in `ops/alerts/portfolio.yaml`, `ReconciliationJob.java`, ADR 0007, the last postmortem `docs/postmortems/2026-10-position-double-apply.md`.
> Structure: what the alert means; impact; first 5 minutes (dashboards, queries, read-only); decision tree; how to pause the consumer safely; who to escalate to (role names, not people); what NOT to do (do not replay the topic from offset 0).
> Max ~1 page. If something is not in the sources, write "TODO: confirm" instead of guessing.

"Use only these sources" and "TODO instead of guessing" are the two lines that prevent invented documentation.

## 3. Plan-first workflows

1. Ask for exploration and a plan only (in Claude Code: plan mode, which reads and runs read-only commands but does not edit source). Ask it to list files, new types, migrations, test list and risks.
2. Review the plan like a design review. This is the cheapest point to correct the approach: a wrong plan costs one message, a wrong implementation costs a reset.
3. Save the approved plan to a file (`docs/plans/INV-1423-cancel-order.md`) so it survives compaction and restarts.
4. Implement in steps, each verified (compile, tests), committing as you go.
5. Ask for a final self-check against the plan: what was done, what deviated and why.

## 4. Spec-driven development

The spec is the durable artifact; the code is regenerated or edited against it.

- Write (or have the agent draft, then you edit) a spec: behaviour, API contract (OpenAPI / AsyncAPI fragment), state transitions, error cases, non-functional requirements, test list.
- Commit the spec next to the code. Review the spec PR before the implementation PR in risky areas.
- The agent implements against the spec and the tests derived from it.
- When behaviour changes later, change the spec first.

Why it fits a regulated environment: the spec is reviewable by product owners, architects and security before code exists, and it is evidence of intent for audit. Trade-off: it costs time up front and goes stale if not maintained; use it for features and risky changes, not for one-line fixes.

## 5. When to restart the context

Restart (clear / new session) when:

- You switch to an unrelated task. Old context is noise.
- Two approaches have failed. The failed attempts in context bias the next one.
- The agent repeats a mistake you already corrected: your correction was probably compacted away.
- The session is long and you see degraded instruction-following.
- You want an independent review: the reviewer should not share the author's context.

How to restart well: ask the agent to write a short handover (goal, decisions made, current state, what failed and why, next step) to a file, review it, start fresh and point at it. Never paste the whole transcript into the new session.

## 6. Small habits that compound

- Give it a fast feedback command (single module, single test) and tell it to use it after each change.
- Ask for small commits so you can review and revert piecewise.
- Ask "what assumptions did you make?" at the end. Unstated assumptions are where the bugs are.
- Ask it to stop and ask when the spec is ambiguous instead of choosing.
- Reference by path and symbol, not by description ("`PositionService.applyFill`", not "the method that updates positions").
- Never paste secrets, customer data or production identifiers; build a synthetic reproduction instead.
