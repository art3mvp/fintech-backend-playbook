# Working with Product

Back to [README](README.md).

The relationship in one line: **Product owns the "what" and "why" and the priority; engineering owns
the "how", the estimate and the technical risk statement; the outcome is shared.** Most friction comes
from crossing those lines silently (engineers redefining scope without saying so, or Product dictating
implementation and dates without asking).

---

## 1. Turning a vague request into a problem statement

Requests usually arrive as solutions: "add a button", "we need recurring investments", "make the
portfolio page faster". Your first job is to recover the problem behind them, because the problem
allows cheaper or better solutions and lets you judge trade-offs.

**Problem statement template** (fits in five lines):

> **Who**: [user segment]
> **Pain / job to be done**: [what they are trying to do and what gets in the way, with evidence]
> **Why now**: [business reason, deadline, regulation, competitor, strategy]
> **Success looks like**: [metric + target + timeframe], **guardrails**: [what must not get worse]
> **Constraints / out of scope**: [regulation, markets, platforms, budget, dates]

Example ("make the portfolio page faster"):

> **Who**: active mobile investors opening the app during market hours.
> **Pain**: the portfolio screen takes 3-6 s to show valuations at market open; app reviews mention it; session
> analytics show 18% drop-off before the screen renders (numbers here are illustrative).
> **Why now**: marketing campaign to active traders next quarter.
> **Success**: p95 time-to-valuation under 1 s at market open; drop-off under 8%. **Guardrails**: valuation
> correctness (no stale prices older than N seconds shown without a marker).
> **Out of scope**: redesign of the screen.

Now the conversation is about *time to valuation*, and options appear: cache last valuation and refresh
asynchronously, precompute positions, send prices via stream, show a "prices as of" marker. Without the
statement you would be optimising whatever was slowest in your service.

## 2. Discovery questions to ask a product owner

Do not fire all of them; pick the ones relevant to the request. Group them so the conversation flows.

**Users and problem**
- Who exactly is this for? Which segment first?
- What do they do today instead? What evidence do we have (support tickets, research, data, competitors)?
- What happens if we do nothing for six months?

**Outcome**
- If this is a success in three months, which number is different? From what to what?
- What must not get worse (guardrails)?
- How will we know it failed, and what would we do then?

**Scope and shape**
- What is the smallest version that would still be valuable? What could we leave out of the first release?
- Which countries, currencies, instruments, platforms (iOS/Android/web) are in the first release?
- Which edge cases matter on day one? (Insufficient cash, market closed, instrument suspended, corporate actions.)

**Constraints**
- Is the date fixed? Why (event, regulation, contract)? What is flexible: scope, date, or neither?
- Any regulatory or compliance requirements (disclosures, suitability, consent, reporting)? Who in compliance owns it?
- Are there dependencies on other teams or vendors?

**Operations and support**
- Who supports this? What will customers contact us about? What can support see and do?
- What manual processes exist today that this changes?

**Rollout and learning**
- Can we roll out gradually (internal → % of users → all)? Any experiment planned?
- Who decides go/no-go, and on what basis?

Close the meeting by **reading back**: "So what I'm hearing is ... Is that right?" and send a written
summary the same day (see [english-for-meetings.md](english-for-meetings.md)).

## 3. Writing a one-page technical proposal (RFC)

Write one when the work is non-trivial, crosses team boundaries, is hard to reverse, or has real
options. Template: [templates/rfc-technical-proposal.md](templates/rfc-technical-proposal.md).
Filled example: [worked/recurring-investments-rfc.md](worked/recurring-investments-rfc.md).

What makes an RFC good:
- **One page for the decision-makers**, details in appendices. The first paragraph says what you want
  people to decide and by when.
- **Options, including "do nothing"**, each with pros, cons, cost, risk. A proposal with one option is
  an announcement.
- **Explicit non-goals**: they prevent scope creep and long comment threads.
- **Risks with mitigations**, not just a list of worries.
- **Rollout, observability and rollback** sections: they show production thinking.
- **Open questions** with owners: the RFC is a tool to get answers, not to look finished.
- A **decision log** at the end; important decisions also go to an ADR
  ([templates/adr.md](templates/adr.md), example [worked/adr-0012-recurring-plan-scheduler.md](worked/adr-0012-recurring-plan-scheduler.md)).

RFC vs ADR: the RFC is the *proposal and discussion* before building; the ADR is the *short, permanent
record* of one decision and its consequences. A single RFC often produces several ADRs.

## 4. Estimating honestly

Why estimates go wrong: unknowns are estimated as if they were known; integration and production
readiness are forgotten; the estimate is anchored by a date someone already said; a single number is
heard as a promise.

Practice:
1. **Break down** into vertical slices; anything larger than a few days gets broken down again.
2. **Include the invisible work**: tests, migrations, observability, runbook, security review, code
   review time, waiting for other teams, rollout, hypercare.
3. **Give ranges with a confidence**: "3 to 5 weeks, about 80% confident" or three-point
   (optimistic / likely / pessimistic). The width of the range *is* information: it shows the uncertainty.
4. **Name the top risks and what would push us to the pessimistic end.**
5. **Turn big unknowns into spikes**: "Give me 2 days to test the exchange adapter with fractional
   quantities; after that I can narrow the range."
6. **Use reference classes**: "Last time we added an order type it took 6 weeks including rollout."
7. **Re-estimate and say so early**: the moment the range moves, tell people, with the reason and the
   options. Bad news early is a gift; bad news late is a failure.

Story points vs time: points help a team plan capacity; stakeholders think in dates. Translate
honestly through observed velocity/throughput, and never use points to compare people or teams.

Forecasting from throughput (Kanban style): if the team finishes 6-10 slices a week and the feature has
~30 slices, a reasonable forecast is roughly 3-5 weeks; teams that track throughput can do this with a
simple Monte Carlo over past weeks rather than estimating each item.

## 5. Communicating trade-offs to non-engineers

- Talk in **user impact, money, risk and time**, not in technologies. "Kafka consumer lag" becomes
  "confirmations could arrive up to a few minutes late during peaks".
- **Quantify** when you can, even roughly; give a range rather than nothing.
- Use a **small options table** (option, what users get, date, risk, cost) and a recommendation.
- **Separate facts from opinions**: "We measured X" vs "I believe Y".
- Analogies help if they are accurate; do not oversimplify risk away.
- **Check understanding**: "Does that trade-off make sense? What would you pick?"
- Put the agreed decision **in writing** with the date and who decided.

Example:

| Option | Users get | Ready | Main risk | Recommendation |
|---|---|---|---|---|
| A. Monthly, EUR, ETFs only | Automatic monthly investing in the most popular products | Quarter end (range 9-11 weeks) | Low | **Yes**: covers most target users |
| B. A + weekly + all currencies | Full flexibility | 14-18 weeks | FX integration, more support cases | Later increment |
| C. Use a vendor's savings-plan module | Fast start | Unknown, contract needed | Lock-in, vendor due diligence time | Investigate only if A slips |

## 6. Handling changing priorities

Changing priorities are a normal part of product work, not an attack on the team. Handle them so the
cost is visible and the switch is clean:

1. **Understand** the reason ("what changed?"). Sometimes a smaller response serves the new need.
2. **Make the cost visible**: what gets paused, what context is lost, what dates move.
3. **Park safely**: merge what is done behind a flag, write a short "where I stopped" note, avoid long-lived branches.
4. **Switch fully**; avoid "a bit of both", which delivers neither.
5. **Update stakeholders** of the paused work yourself.
6. If it happens constantly, bring **data** to a retro or to your manager (e.g. "we changed sprint goal in 4 of the last 6 sprints").

---

## 7. Worked example: "Product wants recurring investments by next quarter"

Setting: Acme Invest. The product owner says in a planning meeting: *"We want recurring investments by
next quarter. Competitors have it; it's on the roadmap."*

### 7.1 Problem statement (after the first conversation)

> **Who**: retail customers who invest regularly (initially: customers who have made 3+ manual buys of
> the same ETF in the last 6 months).
> **Pain**: investing every month is manual; customers forget or delay; some move their regular savings
> to competitors that automate it.
> **Why now**: roadmap commitment for next quarter; competitive gap.
> **Success**: X% of eligible customers with an active plan 90 days after launch; recurring invested
> volume per month; plan retention after 3 executions. **Guardrails**: zero duplicate or missed executions
> without customer notice; failed-execution rate; support contacts per 1,000 executions; reconciliation breaks.
> **Constraints**: launch in the EU markets first; must respect existing appropriateness checks; must
> handle market holidays.

### 7.2 Discovery questions asked (and answers to chase)

| # | Question | Why it matters technically |
|---|---|---|
| 1 | Which frequencies on day one: monthly only, or weekly/bi-weekly too? | Scheduler design, volume, test matrix |
| 2 | Fixed **amount** (invest EUR 100) or fixed **quantity** (buy 2 shares)? | Amount-based needs fractional shares or a remainder rule |
| 3 | Do we support **fractional** quantities on all instruments? | Execution-service and venue capability; may limit instruments |
| 4 | Which instruments: ETFs only, or stocks too? | Order routing, KID/disclosure requirements |
| 5 | What happens if **cash is insufficient** on execution day? Skip, partial, retry? Do we notify? | Core state machine, customer communication, support load |
| 6 | Execution day falls on a **weekend/market holiday**? Next business day? | Calendar dependency (pricing-service has trading calendars?) |
| 7 | Do we **aggregate** all customers' plan orders into one block order, or send one order per customer? | Cost, best-execution policy, allocation logic: a big design fork |
| 8 | Funding: does the plan **pull money** from a bank account (direct debit) or only use the cash balance? | Direct debit = payments integration, mandates, much bigger scope |
| 9 | Can customers **pause, edit, cancel**? Effective when? | Concurrency with an execution already in flight |
| 10 | Which **notifications** (created, executed, failed, skipped)? | notification-service templates, localisation |
| 11 | Any **regulatory** requirements: disclosures at plan creation, costs and charges information, appropriateness? Who in compliance signs off? | Can block launch; get it early |
| 12 | **Multi-currency**: EUR account buying a USD-listed ETF? | FX conversion step, fees, pricing-service FX rates |
| 13 | What can **support** see and do (view plan history, cancel a plan on behalf of customer)? | Back-office API, audit trail |
| 14 | How do we **roll out**? Internal staff first? Percentage? | Flags, eligibility rules |
| 15 | Is the date **fixed** (announced externally?) or a target? | Decides whether scope or date flexes |

Assume the answers: monthly first; fixed amount; fractional supported for the top ETFs only; one order per
customer for MVP (block orders later); insufficient cash = skip and notify, no retry; holidays = next
business day; cash balance only (no direct debit in this quarter); pause/cancel required at launch;
compliance needs a costs disclosure at creation; the date is a target communicated internally only.

Notice how question 8 alone could double the scope: **direct debit funding is a separate project**. Making
it an explicit non-goal is the single most valuable thing in this conversation.

### 7.3 Slices

```mermaid
flowchart TB
  S0["Spike (2-3 days)<br/>fractional orders via execution-service<br/>for top ETFs; trading calendar source"] --> S1
  S1["Slice 1: Plan + scheduled execution<br/>monthly, EUR, top ETFs, cash balance,<br/>internal staff only (flag)"] --> S2
  S2["Slice 2: Skip + notify on insufficient cash,<br/>market-holiday shift, support view"] --> S3
  S3["Slice 3: Pause / edit / cancel,<br/>costs disclosure, audit trail"] --> S4
  S4["Slice 4: Gradual rollout 5% -> 25% -> 100%<br/>of eligible customers + dashboards"] --> L((Launch review))
  L -.next quarter.-> N["Later: weekly frequency, multi-currency with FX,<br/>block orders, direct debit funding"]
```

Every slice is production-quality and releasable; the flag controls who sees it.

Design sketch (detail is in the RFC):

```mermaid
sequenceDiagram
  participant Sch as recurring-plan scheduler<br/>(in order-service)
  participant OS as order-service
  participant PS as portfolio-service
  participant ES as execution-service
  participant NS as notification-service
  Sch->>OS: due plans for business date D (batch, paged)
  OS->>PS: reserve cash (planId, D) idempotent
  alt enough cash
    OS->>OS: create Order (clientOrderId = planId + D)
    OS-->>ES: orders.v1 OrderCreated
    ES-->>OS: executions.v1 Fill
    OS-->>NS: PlanExecuted
  else insufficient cash
    OS-->>NS: PlanExecutionSkipped(reason=INSUFFICIENT_CASH)
  end
```

The key engineering decision: the **idempotency key is (planId, business date)**, so a scheduler retry,
a duplicated message or a redeploy in the middle of a batch cannot create two orders for the same plan on
the same day.

### 7.4 Risks (and what we do about them)

| Risk | Impact | Likelihood | Mitigation |
|---|---|---|---|
| Duplicate execution (retries, two scheduler instances) | Customer money, trust, regulatory | Medium | Idempotency key (planId, date) with unique constraint; single-leader scheduling or a managed scheduler; reconciliation job |
| Fractional support narrower than expected | Scope cut | Medium | Spike first; restrict instruments in MVP |
| Market-open spike: thousands of orders at once | Latency for active traders, venue limits | Medium | Spread executions over a window; rate-limit; separate priority from manual orders |
| Compliance sign-off late | Launch blocked | Medium | Involve compliance in week 1; disclosure copy in parallel with build |
| Insufficient-cash skips generate support load | Ops cost, unhappy customers | High | Pre-execution reminder notification (later), clear skipped message, support FAQ |
| Holiday calendar wrong | Orders on closed markets rejected | Low | Use authoritative calendar; alert on rejection reason spikes |
| Team capacity (one engineer on leave mid-quarter) | Date | Known | Plan around it in the range |

### 7.5 Estimate as given to Product

> "For monthly plans in EUR on the top ETFs, with skip-and-notify, pause/cancel and the costs disclosure,
> my estimate is **9 to 12 weeks** including rollout, roughly 75% confident. That assumes the fractional
> spike confirms what we expect and compliance signs off on the disclosure by week 6. The main things that
> could push it out are the fractional support and the compliance timing. Weekly frequency and
> multi-currency would add roughly 4-6 weeks and I'd recommend them as the next increment. Direct debit
> funding is a separate project and is out of scope. I'll confirm the range after the spike, next Friday."

Notice: range, confidence, assumptions, top risks, what is excluded, and when the range will be refined.

### 7.6 Proposal

The full one-page RFC is in [worked/recurring-investments-rfc.md](worked/recurring-investments-rfc.md) and the
key scheduling decision is recorded in [worked/adr-0012-recurring-plan-scheduler.md](worked/adr-0012-recurring-plan-scheduler.md).

### 7.7 How to tell this in an interview

If asked "how would you approach a new feature like X?", walk through the same skeleton in about two
minutes: *problem and metric → 4-5 key questions (especially the scope-doubling ones) → slices → main
risk and how the design removes it (idempotency) → estimate as a range → rollout behind a flag →
success review.* That shows product thinking and engineering depth at the same time.
