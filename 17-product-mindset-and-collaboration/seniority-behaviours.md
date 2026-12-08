# Seniority behaviours

Back to [README](README.md).

At senior level the question shifts from "can you build it?" to "**do things get better around you?**".
The behaviours below are what interviewers probe in behavioural rounds and what managers use in
promotion cases. For each: what it looks like, what it does not look like, and a phrase you can use.

---

## 1. Ownership

**Looks like**: you take a problem from vague to done, including the unglamorous parts (migration,
docs, runbook, flag cleanup, telling stakeholders); you notice problems outside your ticket and either
fix them or make sure someone owns them; you follow up after launch.

**Does not look like**: doing everything yourself; "not my service" when customers are affected; or
owning so hard that nobody else can touch the code.

**Phrase**: "I'll own getting this to a decision by Thursday; I may not do all of it myself."

## 2. Mentoring

**Looks like**: pairing with less experienced colleagues on hard parts; code reviews that teach the why;
giving them stretch tasks with a safety net; letting them present their work; answering questions in
public channels so others learn too; helping new joiners get their first change to production quickly.

**Does not look like**: taking over the keyboard; answers that make people feel slow; mentoring only the
people similar to you.

Practical tools: a "first-week" onboarding issue list, "good first issues", a recurring 30-minute slot for
questions, explaining your reasoning out loud while debugging.

## 3. Raising the bar without blocking

The tension: you want higher standards, but if you become the gate everything flows through, the team
slows down and stops learning.

**Looks like**:
- Turning a recurring review comment into a **linter rule, a template, a test utility or a short guide**
  so the standard scales without you.
- Distinguishing **blocking** issues (correctness, security, money, data loss) from preferences, and
  saying which is which.
- Proposing standards **with the team** (a short RFC, a retro action), not imposing them.
- Leading by example: your own PRs are small, tested, documented, observable.

**Does not look like**: requesting changes for style preferences, rewriting others' code, holding PRs for days.

## 4. Proposing ideas and getting buy-in

Job descriptions ask for people who are "proactive and willing to help others put forward ideas".
That has two halves: put forward your own ideas well, and create space for others' ideas.

**Getting buy-in for your idea**:
1. **Start from a problem people already feel** (with data: incidents, lead time, support tickets).
2. **Talk to key people one-on-one before the big meeting** ("pre-wiring"); collect objections early
   and improve the idea with them. People support what they helped shape.
3. **Write it down briefly** (one-page RFC) with options and costs.
4. **Propose a small, reversible experiment** instead of a big change: "Let's try it on one service for
   two sprints and measure X."
5. **Share credit** generously; report results honestly, including if it did not work.

**Helping others put forward ideas**: ask quieter colleagues for their opinion first in meetings (before
senior voices anchor the discussion); help a colleague turn an idea into a short proposal; review their
RFC kindly; mention their contribution by name to stakeholders.

Being "curious about new ways of working" fits here: try new tools or practices in a time-boxed way,
measure, share what you learned (including failures), and do not force adoption.

## 5. Disagree and commit

1. **Disagree early, openly and with reasons** (data, user impact, risk), in the right forum, ideally
   proposing an alternative.
2. **Listen properly**: restate the other view until the other person agrees you understood it.
3. **Separate reversible from irreversible decisions**: argue harder about one-way doors (data models,
   public APIs, money flows) than two-way doors (internal tooling choices).
4. When the decision is made, **commit fully**: implement it well, do not say "I told you so", do not
   relitigate in every meeting. Agree a check point ("let's look at the error rate after a month").
5. **Exceptions**: you do not "commit" to something illegal, unethical or unsafe for customers' money;
   you escalate.

**Phrase**: "I still see the risk with X, and I've written it down in the ADR. I'm fully on board with
going this way; let's check the reconciliation numbers after the first month."

## 6. Giving and receiving feedback (SBI)

**SBI = Situation, Behaviour, Impact.** It keeps feedback specific and about observable behaviour, not
about personality.

- **Situation**: when and where. "In yesterday's refinement..."
- **Behaviour**: what the person did, observable, no interpretation. "...you answered three questions that were addressed to the new joiner..."
- **Impact**: the effect on you, the team, the work. "...and I noticed she didn't speak for the rest of the meeting. I'm worried she won't feel safe to ask questions."
- Then **ask and listen**: "How did you see it?" and, if needed, agree what to try next.

Positive feedback uses the same structure and is just as important: "In the incident on Tuesday (S), you
posted an update every 30 minutes even when nothing had changed (B); support told me it saved them dozens
of customer replies (I)."

**Receiving feedback**: say thank you, ask for a concrete example if it is vague, do not defend or explain
in the moment, decide what you will do, and close the loop later ("I tried X after your feedback; did you
notice a difference?"). In a behavioural interview, a story about feedback you received and acted on is
often stronger than one about feedback you gave.

Cultural note for international teams: directness varies across cultures. Some colleagues expect very
direct feedback; others read it as harsh. SBI works in both because it is factual. Give critical feedback
**privately and by voice/video** rather than in writing when you can.

## 7. Managing up

Managing up means making your manager's and stakeholders' job easier so they can help you.

- **No surprises**: bad news early, with what you are doing about it.
- **Bring options, not only problems**: "We have a problem; here are two options; I recommend A; I need you to decide or to unblock B."
- **Know their priorities and pressures**; connect your work to them.
- **Make your work visible** without bragging: short written updates, demos, outcomes with numbers.
- **Ask for what you need**: decisions, context, introductions, feedback, growth opportunities.
- **Use 1:1s well**: bring an agenda (blockers, feedback, career), not only status.
- **Agree on communication preferences**: some managers want a daily line in chat, others a weekly summary.

---

## Self-check: am I acting senior this month?

- Did I ship something users or internal users noticed, and do I know if it worked?
- Did someone else get better because of me (review, pairing, docs)?
- Did I remove a recurring problem instead of working around it again?
- Did I write down at least one decision for the next person?
- Did I raise a risk early, with options?
- Did I ask for feedback, and act on it?
