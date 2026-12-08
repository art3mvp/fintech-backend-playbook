# Your stories (fill these in yourself)

Back to [README](README.md).

Interviewers for this competency will ask "tell me about a time...". Principles from the README get you halfway; a real, specific story gets you the rest. Nothing below is filled in on purpose: **do not invent stories, and do not name your current or past employers**. Use "a payments platform", "a large bank", "my team".

STAR reminder: **Situation** (context, 1-2 sentences), **Task** (your responsibility), **Action** (what YOU did, concrete, technical), **Result** (measurable if possible, plus what you learned). Keep each to about 2 minutes spoken.

---

## 1. AI-generated code that looked right but was wrong

> YOUR STORY HERE
>
> - S: What were you building? Which tool/workflow?
> - T: What was your responsibility for the change?
> - A: What did the agent produce? How did you notice the problem (test, review, static analysis, production)? What exactly was wrong (money, concurrency, idempotency, security, error handling, hallucinated API)? How did you fix it?
> - R: What was the impact avoided or fixed? What did you change in the workflow afterwards (instruction line, hook, test, checklist item)?

## 2. Structuring a multi-agent workflow end to end

> YOUR STORY HERE
>
> - S: What task was big enough to need multiple agents?
> - T: What did you have to deliver, and by when?
> - A: How did you split the work (coordinator/worker, reviewer agent, worktrees)? What did you give each agent (spec, tools, permissions)? How did you integrate and verify?
> - R: Outcome (lead time, quality). What failed (conflicts, telephone game, cost) and what you would do differently?

## 3. Protecting data or security while using AI tools

> YOUR STORY HERE
>
> - S: When did data sensitivity or security come up (a log with customer data, a secret, an untrusted input, a tool permission)?
> - T: What decision did you have to make?
> - A: What did you do (sanitise, synthetic reproduction, deny rule, hook, asked the security/CISO function, used the approved tool)?
> - R: What was the result, and did it become a team rule?

## 4. Teaching or guiding a peer

> YOUR STORY HERE
>
> - S: Who needed help (junior, peer from another team, sceptical senior)?
> - T: What were you trying to change in how they worked?
> - A: What did you show or set up (pairing, checklist, shared instruction file, PR template, skill)?
> - R: How did their work change? Any metric or concrete example?

## 5. Turning a repeated agent mistake into a deterministic guard

> YOUR STORY HERE
>
> - S: Which mistake kept repeating?
> - T: Why did prompting alone not solve it?
> - A: What did you implement (hook, permission rule, CI check, skill, script)?
> - R: Did the mistake stop? Any side effects (slower loop, false positives)?

## 6. Disagreeing with the AI (or with someone relying on it)

> YOUR STORY HERE
>
> - S: When did the agent (or a colleague quoting it) propose an approach you thought was wrong?
> - T: What was at stake?
> - A: How did you evaluate it (evidence, test, docs, benchmark) and communicate the disagreement?
> - R: What was decided, and what did you learn?

## 7. Measuring whether AI tooling helped

> YOUR STORY HERE
>
> - S: Did you or your team ever try to quantify the effect of AI tools?
> - T: What question were you answering?
> - A: What did you measure, and what did you deliberately not measure?
> - R: What did you find (including "no clear effect")?

---

Tips:

- Prefer stories where **you** caught something or designed something, not where the tool was impressive.
- Have numbers ready where honest ones exist (review time, incidents avoided, lead time); say "roughly" if they are estimates.
- Every story should end with what you changed in the system or the team, not only in the code.
