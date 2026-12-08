# English for technical interviews and meetings

Back to [README](README.md).

For a C1 speaker the challenge is rarely vocabulary; it is **speed under pressure**, sounding natural
when disagreeing or buying time, and **thinking aloud** while coding or designing. Having a few phrases
ready reduces cognitive load so your brain can work on the problem.

Tips first:
- **Slow down.** Speaking 10-15% slower than feels natural sounds more confident, not less.
- **Signpost**: say what you are about to do ("I'll first clarify requirements, then sketch the design").
  It structures your answer and helps the listener.
- **Short sentences.** One idea per sentence. Long subordinate clauses are where non-native speakers lose
  the thread.
- **It is fine to ask for repetition**, especially on video calls. Native speakers do it all the time.
- Practise **numbers and units** aloud: "p ninety-nine latency of a hundred and fifty milliseconds",
  "two point five million events per day", "ten to the power of six".

---

## 1. Spoken phrases

### Clarifying the question
- "Just to make sure I understand: you're asking about ..., right?"
- "Could you say a bit more about what you mean by ...?"
- "Are we assuming ... or should I consider ... as well?"
- "What scale should I design for, roughly? Thousands or millions of users?"
- "Sorry, the connection broke up for a second. Could you repeat the last part?"
- "When you say 'fast', is there a target latency in mind?"

### Thinking aloud (coding and design rounds)
- "Let me think out loud so you can follow my reasoning."
- "My first idea is ..., but I see a problem with it: ..."
- "There are two ways to approach this. Option one is ..., option two is .... I'll go with ... because ..."
- "I'm going to start with a simple version and then improve it."
- "Let me write a quick test case to check the edge cases."
- "I'm assuming the input is ...; I'll come back and handle the ... case."
- "This works, but it's O(n squared). I think we can do better with a map."
- "I'm not sure about the exact API name; in a real project I'd check the docs. I'll write it like this for now."

### Buying time
- "That's a good question. Let me think about it for a moment."
- "Give me a second to structure my thoughts."
- "Let me take a step back."
- "I want to give you a proper answer, so I'll take ten seconds."
- "I haven't worked with that directly, but here's how I'd reason about it ..."

### Summarising
- "So, to summarise: ..."
- "Let me recap where we are: we have ..., we still need ..."
- "The key trade-off here is ... versus ..."
- "In short, I'd choose ... because ..., and the main risk is ..."
- "To wrap up the decision and the next steps: ..."

### Agreeing and building on ideas
- "That's a good point, and it also means ..."
- "Building on what you said, ..."
- "Yes, and if we do that, we could also ..."

### Disagreeing politely
- "I see it a bit differently."
- "I agree with the goal, but I'm worried about ..."
- "Could we consider an alternative? ..."
- "I might be missing something, but wouldn't that cause ...?"
- "Let me play devil's advocate for a moment."
- "My concern is ...; what do you think about ...?"
- "I think we have different assumptions about ...; can we check that first?"
- (Committing after disagreement) "OK, I understand the reasoning. I still have a small concern about ...,
  but I'm happy to go with it. Let's check ... after the first release."

### Admitting you don't know (without losing points)
- "I don't know that off the top of my head. My guess would be ..., and here's how I'd verify it."
- "I haven't used that in production. I know the concept: ..."
- "I'd rather not guess on a specific number; I'd check the current documentation."

### Steering the conversation in meetings
- "Can we park that and come back to it at the end?"
- "We have ten minutes left; shall we agree on next steps?"
- "I'd like to hear from [name], who hasn't had a chance yet."
- "Who will own this action?"

### Talking about your experience (behavioural)
- "In my current role, I was responsible for ..."
- "The challenge was that ..."
- "What I did first was ...; then I ..."
- "The reason I chose that approach was ..."
- "As a result, ..."
- "Looking back, I would have ... earlier."
- "What I learned from that is ..."

## 2. Words and patterns that often trip up non-native speakers

| Instead of | Prefer | Why |
|---|---|---|
| "I have a doubt" | "I have a question" | "Doubt" sounds like suspicion in English |
| "Actually" (meaning *currently*) | "Currently", "at the moment" | False friend (Spanish *actualmente*, Russian *актуально*) |
| "Eventually" (meaning *possibly*) | "Possibly", "if needed" | "Eventually" means *in the end* |
| "Assist to a meeting" | "Attend a meeting" | False friend |
| "Make a question" | "Ask a question" | Collocation |
| "Explain me" | "Explain to me" | Grammar |
| "Since three years" | "For three years" | Grammar |
| "Informations", "feedbacks", "advices" | "information", "feedback", "advice" | Uncountable |
| "The process is very fast" (meaning *short*) | "The process takes little time" | Depends; be precise |
| "We must to" | "We must" / "We need to" | Grammar |
| "Discuss about" | "Discuss" | No preposition |

## 3. Pronunciation of common technical terms

Commonly mispronounced: *cache* (like "cash"), *queue* ("kyoo"), *idempotent* (eye-dem-POH-tent or
ih-DEM-po-tent, both heard), *schema* ("SKEE-ma"), *SQL* ("ess-cue-ell" or "sequel"), *Kafka* ("KAHF-ka"),
*Kubernetes* ("koo-ber-NET-eez"), *JSON* ("JAY-son"), *async* ("AY-sink"), *GUID* ("GOO-id"),
*Lambda*, *throughput* ("THROO-put"), *latency* ("LAY-ten-see").

---

## 4. Written templates

Writing is half of the job in a distributed team. Every message below follows the same rule: **the reader
can act without asking you a follow-up question.**

### 4.1 Daily async status (team channel)

> **Yesterday**: finished the cash-reservation call for recurring plans (PR #482, in review).
> **Today**: idempotency tests for re-running a business date.
> **Blockers**: none. **Heads-up**: the trading-calendar endpoint returns UTC dates; I'm checking with
> the Pricing team whether that's intended.

### 4.2 Weekly status to stakeholders

See [templates/weekly-status-update.md](templates/weekly-status-update.md).

### 4.3 Asking for help

Bad: "Hi, do you have a minute?" (then waiting).

Good:
> Hi Ana, a question about `portfolio-service` cash reservations, when you have 10 minutes today.
> **Goal**: reserve cash for a recurring plan execution idempotently.
> **What I tried**: calling `POST /reservations` twice with the same `Idempotency-Key`; the second call returns 409
> instead of the original response (logs: link).
> **Question**: is 409 the intended behaviour for a repeated key, or should it return the original
> reservation? If it's intended, I'll handle 409 as success on our side.
> **Urgency**: not blocking today; blocks the PR merge by Thursday.

Pattern: *goal, what I tried, the specific question, my proposal, urgency.*

### 4.4 Disagreeing politely in writing

> Thanks for the proposal, Marco. I agree we should reduce the load on `order-service` at market open.
> I have one concern about moving the recurring executions to 08:00: some EU venues open later, and
> those orders would sit unrouted, which customers may see as "stuck". Could we instead spread executions
> across the first hour after each venue opens? I'm happy to sketch it in the RFC. If you see a reason the
> 08:00 approach is simpler overall, I'm open to it; let's discuss in Thursday's sync.

Pattern: *thank, agree with the goal, state the concern with a reason, propose an alternative, stay open,
suggest the forum.*

### 4.5 Escalation

> **Subject: Decision needed by Wed: trading-calendar dependency for recurring investments**
>
> Hi Laura,
> **Context**: recurring investments (RFC-031) depend on the Pricing team exposing the trading calendar.
> It was planned for week 4; the Pricing team now estimates week 8 because of their market-data migration.
> **Impact**: without it, the launch moves by ~4 weeks.
> **Options**:
> 1. We contribute the endpoint to `pricing-service` ourselves (~4 days, their review needed). *Recommended.*
> 2. Temporary static calendar file for EU venues for the MVP, replaced later (~2 days, risk of manual errors on holidays).
> 3. Accept the 4-week delay.
> **What I need**: your agreement to option 1 and a word with the Pricing team lead about review capacity.
> I've already talked to Jonas on their team; he's positive but needs his lead's OK.

Pattern: *context, impact, options with recommendation, specific ask, what you've already done.*
Escalation is not complaining or blaming; it is asking someone with more authority to make a decision you
cannot make, early enough for it to matter.

### 4.6 Meeting summary

> **Recurring investments: design review, 12 March**
> **Decisions**: Option A (inside order-service); idempotency key = planId + businessDate; MVP monthly/EUR only.
> **Actions**: [Name] spike on fractional orders, due Fri; [Name] asks Compliance for disclosure wording, due Tue.
> **Open**: block orders, revisit next quarter.
> Corrections welcome by end of day; otherwise this stands.

### 4.7 Saying no with options

> I'd love to include the weekly frequency, but adding it now would push the launch by about 3 weeks
> because the scheduler and the test matrix double. Two options: (a) launch monthly-only on the current
> date and add weekly in the next increment, or (b) keep weekly and move the date. I'd recommend (a),
> since most eligible customers in the data invest monthly. Your call.

### 4.8 Customer-impact incident update

See [templates/incident-update.md](templates/incident-update.md).

### 4.9 Handover across time zones

> **Handover: recurring-plan reconciliation (EOD my time)**
> **State**: fix deployed to staging; reconciliation for 10 March shows 0 breaks; 11 March still running.
> **Next step**: if 11 March shows 0 breaks by your 10:00, promote to prod (pipeline link). If breaks > 0,
> do **not** promote; post counts in #orders-team and I'll pick up in my morning.
> **Contacts**: Ops on-call is Priya today.
