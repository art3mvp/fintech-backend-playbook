# Incident update templates

> Post updates on a fixed cadence (agree it per severity, e.g. every 30 min for high severity) even when
> nothing changed. Facts only; mark estimates as estimates. Never speculate about blame.
> Customer-facing wording is usually approved by support/communications; engineers supply the facts.

---

## A. Internal update (incident channel)

```
[SEV2] [INVESTIGATING | IDENTIFIED | MITIGATED | MONITORING | RESOLVED] <short title>
Update #<n> - <time with time zone>

Impact: <who is affected, what they cannot do, since when; numbers if known, e.g.
         "~1,200 recurring plan executions for today not completed; no duplicates found">
Current status: <what we know now>
Actions in progress: <who is doing what>
Mitigation applied: <flag off / rollback / consumer paused / none yet>
Money impact: <none known | under assessment | quantified: ...>
Customer comms: <none | support informed | status page updated at ...>
Next update: <time>  |  Incident lead: <name>  |  Comms: <name>
```

Example:

```
[SEV2] [IDENTIFIED] Recurring plan executions delayed for 10 March
Update #3 - 10:45 CET

Impact: ~1,200 of ~9,000 plans due today not yet executed. No duplicate orders (verified by query).
Current status: cash-reservation calls to portfolio-service time out since 09:52 after their deploy.
Actions in progress: Portfolio on-call rolling back (ETA 11:00); Orders team prepared re-run of today's date.
Mitigation applied: recurring execution job paused at 10:20 to avoid partial retries.
Money impact: none; no cash reserved without an order.
Customer comms: support informed with holding answer; no status page needed yet.
Next update: 11:15 CET | Incident lead: <name> | Comms: <name>
```

## B. Customer-facing / status page update

```
<Title in user language, e.g. "Delay in scheduled investments">

We're aware that some scheduled investments planned for today have not been carried out yet.
Your money is safe and no investment will be made twice. We're working on it and expect scheduled
investments to be completed today. We'll update this page by <time>.
```

Rules: plain language, what customers experience, what they need to do (often: nothing), reassurance
only if it is true and verified, next update time. No internal names, no blame, no technical jargon.

## C. Resolution message (internal)

```
[RESOLVED] <title> - <time>
Duration: <start> to <end> (<total>), customer impact window: <...>
Impact summary: <final numbers>
Fix: <what resolved it>
Follow-ups: post-incident review on <date>, owner <name>; data corrections <done/none/ticket>
Thanks to: <people/teams>
```

## D. Post-incident review skeleton (blameless)

1. Summary (3 sentences) and impact in numbers.
2. Timeline (detection, key decisions, mitigation, resolution) with times.
3. What went well / what was hard.
4. Contributing factors (technical, process, organisational); "why did it make sense at the time?"
5. Actions: few, specific, owned, dated, tracked to completion. Mark which prevent recurrence and which
   improve detection or mitigation.
