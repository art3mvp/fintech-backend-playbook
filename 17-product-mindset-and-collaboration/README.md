# 17 · Product mindset and collaboration

> The "non-code" half of a senior product-engineering role: how you decide *what* to build, how you
> work with Product, Operations and other teams, how you behave in a delivery team spread across
> countries, and how you prove all of that in a behavioural interview, in English.

## What you must be able to say

1. "I measure my work by the outcome for the user and the business metric it moves, not by the number of tickets I closed; I find out what that metric is before I start."
2. "I slice work into thin vertical slices that ship value end to end, keep risky things behind feature flags, and say explicitly which of scope, time or quality we are trading."
3. "When Product brings a vague request, I turn it into a problem statement, ask discovery questions, write a one-page proposal with options and give estimates as ranges with named risks."
4. "Nothing is done until Operations can run it: runbook, alerts, dashboards, support playbook, rollback. I build it and I run it."
5. "Senior means raising the bar without becoming the bottleneck: I mentor through reviews, write things down, propose ideas with evidence, disagree openly and then commit."

---

## How this directory is organised

| File | What it covers | Revise when |
|---|---|---|
| [README.md](README.md) (this file) | The product-engineering mindset, the map of the whole topic, red flags, interview Q&A, 60-second script | Always first |
| [working-with-product.md](working-with-product.md) | Problem statements, discovery questions, honest estimates, trade-off communication, changing priorities, **worked example: recurring investments** | Before any "how do you work with Product" round |
| [operations-and-cross-team.md](operations-and-cross-team.md) | Operational readiness, runbooks, incidents and customer-impacting bugs, cross-team dependencies and API negotiation, stakeholder updates | Before on-call / production questions |
| [delivery-team-practices.md](delivery-team-practices.md) | Scrum vs Kanban honestly, refinement, DoR/DoD, retros, pairing/mobbing, code review as mentoring, ADRs/RFCs, async across time zones | Before "describe your team's way of working" |
| [seniority-behaviours.md](seniority-behaviours.md) | Ownership, mentoring, raising the bar, buy-in, disagree and commit, SBI feedback, managing up | Before senior / staff-leaning rounds |
| [behavioural-interview.md](behavioural-interview.md) | STAR, picking stories, question map, what strong answers contain, payments-to-investing framing, questions to ask, company research | The day before a behavioural round |
| [english-for-meetings.md](english-for-meetings.md) | Phrases for clarifying, thinking aloud, buying time, summarising, disagreeing; written message templates | The morning of any interview |
| [worked/recurring-investments-rfc.md](worked/recurring-investments-rfc.md) | A fully written one-page RFC for the worked example | To see the RFC template used for real |
| [worked/adr-0012-recurring-plan-scheduler.md](worked/adr-0012-recurring-plan-scheduler.md) | A filled ADR from the same example | To see the ADR template used for real |
| [templates/](templates/) | RFC, ADR, incident update, weekly status, operational readiness checklist, story bank, 30-60-90 plan, PR description | Copy-paste into real work |
| [snippets/](snippets/) | Java: a feature flag guarding a new flow, an experiment assignment + metric | When asked "how do you actually do feature flags / A/B" |

```mermaid
mindmap
  root((Senior product engineer))
    Mindset
      Outcomes over output
      Thin vertical slices
      Explicit trade-offs
      Measure after launch
      You build it, you run it
    Product
      Problem statement
      Discovery questions
      One-page RFC
      Ranges and risks
    Operations
      Readiness checklist
      Runbooks
      Incidents
      Stakeholder updates
    Team
      Refinement, DoR/DoD
      Retros that change things
      Reviews as mentoring
      Async across time zones
    Seniority
      Ownership
      Buy-in
      Disagree and commit
      SBI feedback
    Interview
      STAR story bank
      Questions to ask
      English phrases
```

---

## 1. The product engineering mindset

A *product engineer* is an engineer who owns the problem, not just the ticket. The job title on the
job description ("product engineer mindset ... adjusts to business and product needs ... great user
experience in a timely manner") is asking for evidence of four habits:

1. You know **who the user is and which metric matters**.
2. You **ship small, often and safely**.
3. You make **trade-offs explicitly** and communicate them.
4. You **look at what happened after launch** and own it in production.

### 1.1 Outcomes over output

| Output (what you did) | Outcome (what changed) |
|---|---|
| "Built the limit-order screen API" | "Limit orders went from 0 to 12% of orders in 6 weeks; support tickets about 'price moved before my order executed' dropped" |
| "Migrated pricing-service to a new cache" | "p99 quote latency during market open went from 900 ms to 150 ms; order rejections for stale price dropped by half" |
| "Closed 14 tickets this sprint" | (no outcome; this is activity) |

Why it matters: output is easy to count and easy to fake; outcomes are what the business pays for. An
engineer who asks "what metric is this supposed to move?" can often find a cheaper way to move it,
or discover that the feature is not needed at all.

How to find the metric when nobody tells you:
- Ask the product owner: "If this is a success in three months, what number will be different?"
- Distinguish a **north-star** metric (e.g. *monthly active investors*, *assets under management*) from
  **input metrics** you can actually influence (e.g. *% of new accounts that fund within 7 days*,
  *order success rate*, *time from tap to fill confirmation*).
- Always pair it with a **guardrail metric** that must not get worse (e.g. *order rejection rate*,
  *support contacts per 1,000 orders*, *p99 latency*, *reconciliation breaks*). In a broker, guardrails
  around money correctness are non-negotiable.

### 1.2 Understanding the user and the business

In retail investing the users are not homogeneous:

- **First-time investors**: need clarity, small amounts, reassurance, education; fear of "doing it wrong".
- **Regular savers**: want automation (recurring investments), low fees, a good overview.
- **Active traders**: care about speed, order types, real-time prices, reliability during volatility.
- **Internal users**: Operations, customer support, compliance, finance. They are users too: if a
  feature produces a support ticket nobody can answer, the feature is not finished.

And the business model shapes what "good" means: revenue may come from FX fees on cross-currency
trades, subscription plans, interest on cash, securities lending, or order flow. You do not need to be
an expert, but you should know **how the product makes money and which regulations constrain it**
(suitability/appropriateness checks, best execution, client money segregation, reporting). It changes
technical choices: e.g. an FX conversion step is a revenue line, so its correctness and auditability
matter as much as its latency.

### 1.3 Slicing work thin

**Vertical slice** = a small piece that goes through every layer (API, domain, persistence, events,
UI, monitoring) and delivers something a real user or an internal user can observe.
**Horizontal slice** = "first the whole database layer, then the whole service, then the UI". Horizontal
slices delay feedback and integration risk to the end, which is exactly where you cannot afford it.

```mermaid
flowchart LR
  subgraph Horizontal["Horizontal (avoid)"]
    direction TB
    H1[Sprint 1: all tables] --> H2[Sprint 2: all services] --> H3[Sprint 3: all UI] --> H4[Sprint 4: integrate and pray]
  end
  subgraph Vertical["Vertical (prefer)"]
    direction TB
    V1[Slice 1: one monthly plan, one ETF, EUR only, internal users] --> V2[Slice 2: any ETF, pause/cancel] --> V3[Slice 3: weekly frequency, notifications] --> V4[Slice 4: multi-currency with FX]
  end
```

Techniques to slice thinner:
- **By user path**: happy path first, then edge cases (insufficient cash, market closed, instrument suspended).
- **By data variation**: one currency, one market, one instrument type first.
- **By audience**: internal staff → small % of customers → everyone (needs feature flags, see 1.7).
- **By manual step**: let Operations do one step by hand at first ("concierge" / "Wizard of Oz") if the volume is tiny and the step is safe to do manually.
- **By interface**: read-only view before write actions.

**MVP vs prototype vs spike**:

| | Purpose | Quality bar | Goes to production? |
|---|---|---|---|
| **Spike** | Answer a technical question ("can the exchange adapter handle fractional quantities?") | Throwaway, time-boxed | No |
| **Prototype** | Answer a product/UX question ("do users understand a recurring plan?") | Throwaway, can be clickable mock or hack | No (or behind a flag for a test panel) |
| **MVP** | The smallest thing that delivers real value and lets you *learn from real usage* | Production quality for what it does, narrow scope | Yes |

The key misunderstanding to avoid: **MVP is narrow, not sloppy**. In a broker, the MVP of recurring
investments can support one frequency and one currency, but it must not double-buy, lose an order, or
take cash it should not take. Reduce *scope*, never *correctness*.

### 1.4 Trading scope, time and quality explicitly

The classic triangle has a hidden fourth side, **risk**. When a date is fixed you can change scope;
you can occasionally add people early (rarely late); you should almost never silently cut quality,
because the bill arrives later with interest (incidents, rework, slower future delivery).

What makes it senior is saying it **out loud and in writing**:

> "We can hit the 1 March date if we launch with monthly plans in EUR only. Weekly plans and
> multi-currency would move to the next increment. If we keep the full scope, my estimate is mid-April
> with the main risk being the FX integration. I recommend the reduced scope; which would you prefer?"

Rules of thumb:
- Present **options**, each with what you get, what it costs, and the risk.
- Make a **recommendation** and say why. Product decides priority; you own the technical risk statement.
- Things that are **not tradeable** in fintech: money correctness, idempotency of financial operations,
  security, regulatory obligations, auditability. Say this calmly and early, not as a veto at the end.

### 1.5 Build vs buy

Typical candidates in a broker: KYC/identity verification, market data feeds, notification delivery
(email/push/SMS), feature-flag platform, payment initiation, tax reporting, search.

Questions to ask:
1. **Is it our differentiator?** Build what makes customers choose you (the investing experience,
   portfolio insights). Buy commodity (SMS delivery, identity checks).
2. **Total cost of ownership**: licence vs engineers' time, *including running it forever* (upgrades,
   on-call, security patches, compliance evidence).
3. **Time to market**: buying is usually faster to start, slower to customise.
4. **Lock-in and exit cost**: data portability, contract length, can we wrap it behind our own interface?
5. **Regulatory/vendor risk**: outsourcing of critical functions in financial services usually requires
   vendor due diligence, exit plans and data-residency answers. Involve risk/compliance early.
6. **Integration fit**: APIs, events, SLAs, rate limits, multi-country support.

Senior answer pattern: "Buy the commodity, wrap it behind an interface we own (an anti-corruption
layer), and keep the domain logic and data on our side so we can switch later."

### 1.6 Saying no, with options

A flat "no" ends the conversation; "no, but" keeps you a partner. Structure:

1. Acknowledge the goal: "I understand we want X so that users can Y."
2. State the constraint with the reason: "Doing it in two weeks means skipping the idempotency work on
   order creation, which risks duplicate orders."
3. Offer options: "We could (a) ship a reduced version, (b) ship it to internal users first, (c) move
   the date to ...".
4. Recommend: "I'd go with (a) because ...".
5. Hand back the decision on priority: "Your call on which matters more."

### 1.7 Feature flags and experiments

**Feature flags** decouple *deploy* (code is in production) from *release* (users see it). Types:

| Type | Lifetime | Example |
|---|---|---|
| Release toggle | Days to weeks, then **removed** | `recurring-investments.enabled` |
| Ops toggle / kill switch | Long-lived | `execution.route-to-backup-venue`, disable a non-critical consumer under load |
| Permission/entitlement | Long-lived | Premium-plan features, country availability |
| Experiment toggle | Duration of the experiment | `onboarding-funding-prompt` variant A/B |

Trade-offs and rules:
- Every flag is a branch in production: **test both paths**, **give each release flag an owner and an
  expiry**, and delete it when it reaches 100%. Old flags are technical debt with a fuse.
- Evaluate flags **at the edge of the new flow** (one decision point), not scattered through 20 classes.
- **Default to the safe value** when the flag service is unreachable (usually "off" for new features).
- For event-driven flows, decide where the flag is evaluated: at the command side (order-service decides
  whether to create the recurring order) rather than each consumer re-evaluating, otherwise you get
  half-on states.
- Flags are not a substitute for backward-compatible schemas and migrations.

**A/B experiment basics** (enough to discuss with a product analyst, not to be one):
- **Hypothesis**: "Showing a 'set up a monthly plan' prompt after the first deposit will increase the
  share of new investors with an active plan after 30 days from 8% to 10%."
- **Primary metric** (one), **guardrails** (cash-balance errors, cancellations within 24 h, support contacts).
- **Randomisation unit**: usually the account or user, assigned **deterministically** (hash of experiment
  key + account id) so a user always sees the same variant across devices and sessions.
- **Sample size and duration decided up front** with the analyst; do not stop the test the moment it
  "looks significant" (peeking inflates false positives). Run at least full weekly cycles.
- **Sample ratio mismatch**: if you planned 50/50 and see 53/47, something is broken in assignment or
  logging; fix it before trusting results.
- In regulated investing, some things are **not** A/B-testable (e.g. the content of risk warnings or
  suitability questions may be fixed by regulation). Check with compliance.

Code: [RecurringPlanService.java](snippets/src/main/java/com/acme/invest/order/recurring/RecurringPlanService.java)
(flag-guarded new flow) and [ExperimentAssignment / ExperimentMetrics](snippets/src/main/java/com/acme/invest/experiment/) show both in Java 21; overview in [snippets/README.md](snippets/README.md).

### 1.8 Technical debt as a product conversation

"We need a refactoring sprint" rarely wins. Debt is a **business risk or a speed tax**, so describe it
in those terms:

| Engineer framing | Product framing |
|---|---|
| "The order state machine is a mess of if-statements." | "Every new order type costs us ~3 weeks instead of ~1, and the last two incidents came from this code. Fixing it is ~2 weeks; it pays back after the next order type." |
| "We're on an old Spring Boot version." | "Our current version stops getting security fixes on date X (check). After that, any CVE becomes an emergency upgrade under pressure." |
| "Tests are flaky." | "We lose about a day a week re-running pipelines; releases slip and we've shipped one bug that a flaky test was hiding." |

Practices that work: keep a visible **debt register** with cost of delay; agree a standing capacity share
(many teams use something like 15-25%, pick what your team agrees); **pay debt where you are working**
(boy-scout rule inside feature work); attach debt items to the roadmap item they slow down.

### 1.9 Measuring success after launch

Shipping is the midpoint, not the end. Before launch, write down:
- the success metric and target, the guardrails, and **when** you will look (e.g. 2 and 6 weeks after 100%);
- the dashboard that shows it (business + technical metrics side by side);
- the decision you will take depending on the result (iterate, scale, roll back, remove).

After launch: hold a short **launch review** with Product: did it move the metric? what surprised us?
what do support tickets say? Then **remove the flag** and update docs.

### 1.10 You build it, you run it

The team that builds a service is on call for it. Why: the people who wrote it diagnose fastest, and the
pain of operating bad code creates the feedback loop that improves it. What it requires:
- Observability designed in (metrics, logs with correlation ids, traces, business dashboards).
- Alerts on **symptoms users feel** (order failure rate, fill latency), not just CPU.
- Runbooks, sane on-call rotation, blameless post-incident reviews with actions that actually get done.
- Product agreeing that reliability work competes fairly for capacity (error budgets help make that objective).

See [operations-and-cross-team.md](operations-and-cross-team.md).

---

## 2. Working with Product (summary)

Full detail and the worked example in [working-with-product.md](working-with-product.md).

```mermaid
flowchart LR
  A[Vague request] --> B[Problem statement<br/>who, pain, metric, constraints]
  B --> C[Discovery questions<br/>with PO, Ops, Compliance]
  C --> D[Options + one-page RFC]
  D --> E[Estimate as ranges<br/>risks, spikes]
  E --> F[Decision on scope/date]
  F --> G[Thin slices behind flags]
  G --> H[Launch + measure]
  H -->|learn| B
```

- **Problem before solution**: "Recurring investments" is a solution; the problem is "regular savers
  stop investing because doing it manually every month is friction".
- **Estimates are ranges with confidence and named risks**, never a single date pulled from the air.
  Unknowns become **time-boxed spikes** that convert uncertainty into information.
- **Trade-offs for non-engineers**: talk about user impact, money, risk and dates, not frameworks.
- **Changing priorities** are normal; make the cost visible ("switching now means X is paused at a safe
  point, and we lose about N days of context") and then switch cleanly.

## 3. Working with Operations and other teams (summary)

Full detail in [operations-and-cross-team.md](operations-and-cross-team.md) and the
[operational readiness checklist](templates/operational-readiness-checklist.md).

- Involve Operations **at design time**, not at go-live.
- Every customer-impacting feature needs: runbook, alerts, dashboards, support FAQ, a manual fallback,
  and a rollback plan.
- During incidents: stabilise first, communicate on a cadence, one incident lead, fix forward or roll back
  based on risk, blameless review afterwards.
- Cross-team dependencies: agree API contracts early (contract-first, versioned), write down who owns
  what and by when, escalate early when a dependency slips.

## 4. Delivery team practices (summary)

Full detail in [delivery-team-practices.md](delivery-team-practices.md).

- Use the process that fits the work: Scrum for planned product increments, Kanban for flow-heavy work
  (platform, ops). Be honest that most teams run a hybrid.
- Refinement exists to make work small and clear; DoR/DoD are checklists, not bureaucracy.
- A retro that does not produce one owned, small action is a meeting, not a retro.
- Code review is the cheapest mentoring tool you have; make it kind, specific and fast.
- Remote, multi-country team: default to writing, decisions documented, overlap hours protected,
  messages that can be acted on without a follow-up call.

## 5. Seniority behaviours (summary)

Full detail in [seniority-behaviours.md](seniority-behaviours.md).

Ownership end-to-end · mentoring · raising the bar without blocking · proposing ideas with evidence and
getting buy-in · disagree and commit · feedback with SBI · managing up (no surprises, bring options).

## 6. Behavioural interview (summary)

Full detail in [behavioural-interview.md](behavioural-interview.md) and the
[story bank template](templates/story-bank.md). STAR, with most of the time on **Action** (what *you*
did) and a measurable **Result** plus what you learned.

---

## Templates

| Template | Use it for |
|---|---|
| [templates/rfc-technical-proposal.md](templates/rfc-technical-proposal.md) | One-page proposal before building something non-trivial |
| [templates/adr.md](templates/adr.md) | Recording one architecture decision and its consequences |
| [templates/incident-update.md](templates/incident-update.md) | Internal and customer-facing updates during an incident |
| [templates/weekly-status-update.md](templates/weekly-status-update.md) | Async weekly update for stakeholders |
| [templates/operational-readiness-checklist.md](templates/operational-readiness-checklist.md) | Go-live gate for a new service/feature |
| [templates/story-bank.md](templates/story-bank.md) | Behavioural interview preparation (STAR) |
| [templates/30-60-90-day-plan.md](templates/30-60-90-day-plan.md) | First three months in a new team, also an interview talking point |
| [templates/pr-description.md](templates/pr-description.md) | Pull requests that reviewers can review quickly |

## Code snippets

- [snippets/src/main/java/com/acme/invest/order/recurring/RecurringPlanService.java](snippets/src/main/java/com/acme/invest/order/recurring/RecurringPlanService.java): new recurring-plan flow guarded by a release flag (safe default, one decision point per entry, kill switch on execution) with crash-safe idempotent execution.
- [snippets/src/main/java/com/acme/invest/flags/FeatureFlags.java](snippets/src/main/java/com/acme/invest/flags/FeatureFlags.java) and [OpenFeatureFlags.java](snippets/src/main/java/com/acme/invest/flags/OpenFeatureFlags.java): a small port we own, backed by the vendor-neutral OpenFeature SDK.
- [snippets/src/main/java/com/acme/invest/experiment/ExperimentAssignment.java](snippets/src/main/java/com/acme/invest/experiment/ExperimentAssignment.java): deterministic variant assignment by hashing.
- [snippets/src/main/java/com/acme/invest/experiment/ExperimentMetrics.java](snippets/src/main/java/com/acme/invest/experiment/ExperimentMetrics.java): exposure and conversion counters with Micrometer, low cardinality tags.
- [snippets/src/test/java/com/acme/invest/experiment/ExperimentAssignmentTest.java](snippets/src/test/java/com/acme/invest/experiment/ExperimentAssignmentTest.java): checks stability and split.
- [snippets/pom.xml](snippets/pom.xml) and [snippets/README.md](snippets/README.md): build file and how to wire a flag provider.

---

## Common mistakes / red flags

In the job and in interviews these signal "not senior yet":

- **Ticket-taker**: "I implemented what was in the story." No curiosity about why or for whom.
- **Gold-plating**: building the generic framework for a feature nobody has validated.
- **Silent quality cuts** to hit a date, discovered later as incidents.
- **Single-point estimates** given under pressure, then missed without early warning.
- **Saying no without options**, or saying yes to everything and missing everything.
- **Horizontal slicing**: nothing demoable until the end.
- **Flags that never die**; flags evaluated in many places; no test of the "off" path.
- **Declaring victory at deploy**: no metric, no dashboard, no follow-up.
- **Throwing it over the wall** to Operations: no runbook, alerts that wake people up for nothing.
- **Blame in incidents** ("X broke production") instead of "the system allowed this; here is how we change the system".
- **Hero culture**: always the one who fixes things at 2 a.m. and never the one who makes it unnecessary.
- **Reviews as gatekeeping**: nitpicks, delays, rewriting others' code in comments.
- **Behavioural answers that say "we"** throughout, with no clear personal action, no result, no learning.
- **Bad-mouthing a past team or employer**, or blaming Product.
- **Using AI tools as an excuse** ("the AI wrote it") instead of owning every line you ship.

---

## Interview questions

**1. What does "product engineer mindset" mean to you?**
Owning the problem rather than the ticket: knowing who the user is and what metric the work should move,
shipping in small safe increments, making trade-offs explicit with Product, and checking after launch
whether it worked and how it behaves in production. The code is a means; the outcome is the goal.

**2. How do you decide what to build first?**
By value and risk: the thinnest vertical slice that delivers something a real user can use and that
retires the biggest risk early (technical or product). For recurring investments, that is one monthly
plan, one currency, executing a real order end to end for internal users, because the risky part is the
scheduler-to-order path and idempotency, not the settings screen.

**3. Product wants a feature by a date you think is unrealistic. What do you do?**
Understand why the date matters (marketing launch? regulation? competitor?). Then give options: reduced
scope that fits, full scope with a range and the main risks, or a phased release. Recommend one, make
the trade-off explicit in writing, and never cut correctness or security silently. If the date is truly
fixed, scope becomes the variable.

**4. How do you estimate?**
Break down into slices, estimate as a range (best/likely/worst or a confidence level), list the
assumptions and the top risks, and convert big unknowns into time-boxed spikes before committing. Re-
estimate as we learn and communicate changes early. I compare against actuals from similar past work
rather than trusting gut feeling.

**5. How do you handle technical debt?**
I make it visible as business cost: slower delivery, incident risk, security exposure. I keep a register,
tie items to the roadmap work they slow down, pay small debt inside feature work, and argue for bigger
items with a concrete payback. A standing capacity share agreed with Product avoids negotiating every item.

**6. What is the difference between an MVP and a prototype?**
A prototype is throwaway and answers a question; an MVP goes to production and delivers real value with
narrow scope. In finance an MVP can be small but must be correct: no duplicate orders, no lost money.

**7. How do you use feature flags safely?**
One decision point per flow, safe default if the flag service fails, both paths tested, owner and expiry
for release flags, removal after full rollout. Separate release flags from long-lived kill switches and
entitlements. Flags do not replace backward-compatible schemas.

**8. Explain the basics of an A/B test to a product owner.**
We split users randomly and consistently into groups, show each group a different version, and compare
one primary metric while watching guardrails. We agree the sample size and duration before starting and
do not stop early because it looks good, otherwise we fool ourselves. If the split itself looks unbalanced
we fix the setup before reading results.

**9. Build vs buy: how do you decide?**
Build the differentiator, buy the commodity. Compare total cost of ownership including operating it,
time to market, lock-in and exit cost, regulatory requirements for outsourcing, and integration fit. If
we buy, wrap it behind our own interface so we can switch.

**10. How do you make sure Operations can support what you ship?**
Involve them in design, then go through an operational readiness checklist before go-live: runbook,
alerts on user-facing symptoms, dashboards, support FAQ, manual fallback, rollback, data fixes procedure.
Do a walkthrough with them and keep a hypercare period after launch.

**11. How do you measure success after launch?**
Agree the metric, target, guardrails and review date before launch; build the dashboard as part of the
feature; hold a launch review; decide to iterate, scale, or remove. Then clean up flags and docs.

**12. Tell me how you'd turn "we want recurring investments" into work.**
Problem statement (regular savers want to invest automatically; metric: share of active investors with a
plan, recurring volume), discovery questions (frequencies, cash shortfalls, market holidays, fractional
shares, notifications, regulation), options, one-page RFC, slices (internal pilot → monthly EUR → pause/
cancel → weekly → multi-currency), estimates as ranges with risks, flag-guarded release, success review.

**13. What does "you build it, you run it" require from the team and from the organisation?**
From the team: observability, actionable alerts, runbooks, blameless reviews. From the organisation: a
sustainable on-call rotation, time to fix what on-call reveals, and Product treating reliability as part
of the roadmap (error budgets help).

**14. How do you work with a remote team in another country and time zone?**
Write by default: decisions, context and status in shared docs and tickets so nobody waits for a call.
Protect overlap hours for discussions that need them, rotate inconvenient meeting times, summarise
meetings in writing, and write messages that can be acted on without a follow-up.

**15. How do you handle changing priorities?**
Ask what changed and why, make the cost of switching visible, park current work at a safe point
(merged behind a flag, notes written), and switch cleanly rather than half-doing both. If priorities
change constantly, I raise it as a pattern with data in a retro or with the manager.

**16. How do you push back on a product decision you disagree with?**
In private first, with data and the user impact, and with an alternative. If the decision stands and it
is not a safety, legal or ethical issue, I disagree and commit: I support it fully and we measure it.

**17. How do you use AI tools in product engineering responsibly?**
To go faster on well-understood work (boilerplate, tests, exploration, drafting docs), never to outsource
understanding. I review and can explain every line, keep secrets and customer data out of prompts as per
company policy, verify against docs and tests, and I am accountable for what I merge.

---

## Explain it in 60 seconds

> "For me, being a product engineer means I own outcomes, not tickets. Before I build something I want to
> know who the user is and what number should move, and what must not get worse; in a broker that is
> usually money correctness and reliability. Then I slice the work thin, vertically, so we ship something
> real early, behind a feature flag, to internal users first. When there is pressure on dates I put the
> trade-off on the table explicitly: we can cut scope, we can move the date, but we do not cut
> correctness. I estimate in ranges and name the risks, and I turn unknowns into short spikes. I involve
> Operations from the design stage, and nothing is done until there is a runbook, alerts and a rollback
> plan, because my team runs what it builds. After launch I look at the metric with Product and decide
> what to do next, and I remove the flag. Around all that, in a distributed team, I write things down,
> I give and ask for feedback directly, and when I disagree I say it with data and then commit."
