# ADR-NNNN: <decision in one imperative sentence>

- **Status:** Proposed | Accepted | Superseded by ADR-XXXX | Deprecated
- **Date:** YYYY-MM-DD
- **Deciders:** <roles, e.g. order-service tech lead, platform architect, product owner>
- **Consulted:** <security, operations, compliance, data, as relevant>
- **Related:** <tickets, design doc, previous ADRs>

## Context

What problem forces a decision now? State facts, not opinions:
- the goal (business or technical) and the deadline or trigger;
- current architecture and its measured limits (numbers, incidents, cost);
- constraints that are not negotiable (regulation, data residency, team size, budget, existing contracts).

## Decision drivers

Ranked. The ranking is what makes the decision reviewable later.
1. <e.g. no client-visible downtime>
2. <e.g. no possibility of a double debit>
3. <e.g. reversible within one day>
4. <e.g. operable by the current team without new on-call skills>

## Options considered

### Option A: <name>
Short description. Pros. Cons. Cost/effort. Main risk and how it would be mitigated.

### Option B: <name>
...

### Option C: do nothing / defer
Always include it: it forces you to say what happens if you do not act.

## Decision

We choose **Option X** because <map it explicitly to the ranked drivers>.

## Consequences

- **Positive:** what gets better, measurably.
- **Negative / accepted trade-offs:** what gets worse and why we accept it.
- **Risks and mitigations:** each risk with an owner and an early-warning signal (metric/alert).
- **Follow-ups:** work this creates (tickets), and the date or condition to revisit this decision.

## Validation

How we will know it worked: success metrics, the experiment or rollout plan, the rollback trigger.
