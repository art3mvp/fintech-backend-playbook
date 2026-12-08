# Delivery team practices

Back to [README](README.md).

Interviewers ask "how does your team work?" to see whether you understand **why** the practices exist and
whether you would improve them, not whether you can recite the Scrum Guide. Be honest: most teams run a
hybrid, and that is fine if it is deliberate.

---

## 1. Agile, honestly

The underlying ideas are simple: **short feedback loops, small batches, the team that does the work
plans the work, and regular reflection to improve.** Ceremonies are tools for those ideas; if a ceremony
no longer serves one, change it.

| | Scrum | Kanban |
|---|---|---|
| Cadence | Fixed sprints (often 2 weeks) with a sprint goal | Continuous flow, no sprints required |
| Planning | Sprint planning commits to a goal | Pull the next item when capacity frees up |
| Limits | Implicit (sprint capacity) | Explicit **WIP limits** per column |
| Metrics | Velocity (team-internal), sprint goal met | Lead time, cycle time, throughput, WIP |
| Roles | PO, Scrum Master, developers | No prescribed roles |
| Fits best | Product increments with a roadmap, needs a rhythm with stakeholders | Interrupt-heavy work: platform, ops, support rotations, maintenance |
| Typical failure | "Mini-waterfall" sprints, goals that are just ticket lists, carry-over every sprint | Endless WIP, no reflection, no prioritisation discipline |

Honest observations you can share:
- Sprint commitments are **forecasts**, not contracts; treating them as contracts leads to padding and hidden work.
- **WIP limits** are the most underused tool: finishing beats starting. Two things in progress per person is often already too many.
- **Cycle time** (start to done) is the metric that best predicts how quickly you can respond to the business.
- The **DORA metrics** (deployment frequency, lead time for changes, change failure rate, time to restore)
  are a good, widely used set for delivery performance; check the latest DORA report for current definitions.
- An "agile" team that releases every two months is not getting the feedback loop that makes agile work.
  Continuous delivery behind flags matters more than the choice of ceremony.

## 2. Refinement

Purpose: make upcoming work **small, clear and valuable enough** to start, with shared understanding.

Good refinement:
- The PO brings the **problem and the outcome**, engineers bring questions, options and slicing ideas.
- Items are **sliced vertically** until each is a few days of work.
- Acceptance criteria are written as **examples** ("Given a plan for EUR 100 and a cash balance of EUR 80,
  when the plan executes, then the execution is skipped and the customer is notified").
- Unknowns become **spikes** with a time box and a question to answer.
- Operations/compliance concerns are captured, not discovered at go-live.
- It is **short and frequent** (e.g. 1 hour weekly) and a few people pre-read before, so the meeting is for discussion.

## 3. Definition of Ready / Definition of Done

**Definition of Ready** (guideline, not a gate that blocks everything):
- Problem/outcome clear; acceptance criteria as examples.
- Small enough (fits in a few days).
- Dependencies identified and contract agreed or stubbed.
- Design approach understood (link to RFC/ADR if relevant).
- UX/copy available if user-facing; compliance input if needed.

**Definition of Done** (applies to every item; this is where quality lives):
- Code reviewed and merged to main; CI green.
- Tests at the right level (unit, integration with Testcontainers where relevant, contract tests).
- Observability: metrics, logs, alerts for new failure modes.
- Feature flag configured (default off) and tested both ways.
- Docs updated: API spec, runbook entry, ADR if a decision was made.
- Deployed to production (behind the flag if not yet released). "Done but not deployed" is not done.
- PO accepted the behaviour.

Why a DoD matters: it turns "quality" from a debate into a shared, explicit standard, and it prevents the
invisible work (observability, docs) from being dropped under pressure.

## 4. Retrospectives that change something

Most retros fail by producing many sticky notes and no change. A retro that works:

1. **Check last retro's actions first.** If nothing happened, discuss why before adding more.
2. **Use data when possible**: cycle times, incidents, carry-over, interruptions, not just feelings.
3. **Pick one or two topics** and go deep (5 whys, root causes), rather than touching ten.
4. **One to three actions**, each **small, specific, owned, with a date**. "Improve communication" is not an action; "PO and tech lead do a 15-minute pre-refinement on Mondays for the next 3 weeks, then we review" is.
5. **Psychological safety**: the facilitator protects quieter people, no blame; rotate facilitation (including remote colleagues).
6. Vary the format occasionally to avoid autopilot (timeline, start/stop/continue, sailboat, 4Ls).

## 5. Pairing and mobbing

| | When it pays off | When it does not |
|---|---|---|
| **Pairing** | Onboarding, complex or risky changes (money flows), knowledge spreading, unblocking someone | Trivial changes; when both people are exhausted; as a permanent mandate nobody chose |
| **Mob/ensemble** | Kick-off of a new design, tricky incident follow-up, agreeing team conventions, learning a new tool together | Routine work; large groups without a facilitator |

Remote practice: one shared IDE session or screen share, swap driver every 15-25 minutes, the navigator
thinks ahead and the driver types, cameras optional but voice always, short breaks. Pairing also replaces
part of code review: changes written in a pair need a lighter review.

With AI coding assistants, pairing changes but does not disappear: pairing on **reviewing and steering**
generated code, and on prompts/specs, is a good way to share judgement about what to accept.

## 6. Code review as mentoring

Review goals in priority order: **correctness and safety → design and maintainability → knowledge sharing → style** (and style should be automated by formatters/linters, not discussed).

Habits:
- **Review fast**: within a few working hours. Slow reviews are the main reason PRs grow large.
- **Small PRs** (ideally under a few hundred lines of meaningful change); ask for splits kindly.
- **Explain the why**, link to docs or ADRs, and ask questions instead of giving orders:
  "What happens if this message is delivered twice?" teaches more than "Add idempotency."
- **Label comment weight**: `blocking:`, `suggestion:`, `nit:`, `question:`, `praise:`. Authors then know what must change.
- **Praise specific good things**; it reinforces patterns you want.
- **Approve with comments** when remaining points are minor and you trust the author to address them.
- **Move long threads to a call**, then write the outcome in the PR.
- For juniors: pick the two or three most important points, not twenty; offer to pair on the bigger one.
- For AI-generated code: review it with the same rigour as human code; ask the author to explain the
  non-obvious parts. "The assistant suggested it" is not a reason.

PR authors help reviewers with a good description: [templates/pr-description.md](templates/pr-description.md).

## 7. Documentation habits

- **Docs as code**: in the repo, reviewed in PRs, versioned with the code.
- **README per service**: what it does, how to run it locally, how to deploy, owners, links to dashboards and runbooks.
- **ADRs** for decisions that are hard to reverse or that people will ask "why?" about later
  ([template](templates/adr.md)). Short, immutable; a changed decision gets a new ADR that supersedes the old one.
- **RFCs** for proposals that need discussion before building ([template](templates/rfc-technical-proposal.md)).
- **API specs** (OpenAPI/AsyncAPI) as the source of truth for contracts.
- **Runbooks** linked from alerts.
- Write for the reader who joins in a year. Delete or mark outdated docs: wrong docs are worse than none.

## 8. Async communication across locations and time zones

A team split across countries (for example engineers in two European countries with product in a third)
works when **writing is the default and meetings are the exception**.

Practices:
- **Decisions are written** where everyone can find them (ticket, RFC, ADR, team channel), with the
  reasoning. "We decided in a call" without a written note means half the team did not decide.
- **Protect overlap hours** for things that need real-time discussion; keep the rest of the day for focus.
- **Rotate inconvenient meeting times** so the same location does not always take the early/late slot.
- **Record or summarise** meetings: 3-5 bullets of decisions and actions, posted in the channel.
- **Write messages that can be acted on without a follow-up**: context, the question, options, your
  recommendation, the deadline. Not "hi, do you have a minute?" (send the question with the greeting).
- **Status is visible** (board, short daily async update), so nobody needs a meeting to know where things are.
- **Clear ownership on handovers** between time zones: "I'm handing over X; current state; next step; what to do if Y."
- **Over-communicate tone** in writing: text without voice reads colder than intended. A short friendly
  sentence costs nothing; avoid sarcasm and irony across cultures.
- Respect **local holidays and working hours**; schedule messages if your tool allows it.
- Choose the medium: chat for quick and ephemeral; ticket/doc for anything that must be found later;
  a call when a thread has gone back and forth three times or emotions are rising.

Message templates (status, asking for help, disagreeing politely, escalation) are in
[english-for-meetings.md](english-for-meetings.md#4-written-templates).
