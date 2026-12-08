# Postmortem: <short title, e.g. "Fills delayed up to 47 minutes on executions.v1 partition 7">

> Blameless: we describe what the system and the process allowed to happen, not who "made a
> mistake". If a person could make this error, the system made it easy; the action items fix the
> system. Names appear only in the timeline as roles (on-call engineer, incident commander).

| Field | Value |
|---|---|
| Incident id | INC-YYYY-NNN |
| Date | YYYY-MM-DD |
| Severity | SEV1 / SEV2 / SEV3 (definition in the on-call handbook) |
| Status | Draft / In review / Final |
| Authors | |
| Incident commander | |
| Services involved | |
| Detection | Alert name / customer report / internal user (how did we learn about it?) |

## 1. Summary (3-5 sentences)

What happened, to whom, for how long, and how it was resolved. Readable by someone outside the team.

## 2. Impact

- Customers affected (count or percentage, which countries/products):
- Duration of customer impact (start - end, timezone UTC):
- Business impact (orders delayed/failed, fills not visible, notional affected, support contacts):
- SLO impact: error budget consumed (e.g. "38% of the 30-day budget of order-placement availability"):
- Data impact: any data lost, duplicated or inconsistent? Reconciliation status:
- Regulatory / external reporting needed? (yes/no, owner):

## 3. Timeline (UTC)

| Time | Event |
|---|---|
| hh:mm | Triggering change or event (deploy, config change, market event) |
| hh:mm | First customer impact (from metrics, not from when we noticed) |
| hh:mm | Alert fired / first report |
| hh:mm | Acknowledged by on-call |
| hh:mm | Incident declared, IC assigned |
| hh:mm | Key hypothesis / diagnostic step |
| hh:mm | Mitigation applied |
| hh:mm | Impact ended (from metrics) |
| hh:mm | Incident resolved / follow-up recovery (replay, reconciliation) complete |

Derived durations: time to detect (TTD), time to acknowledge, time to mitigate (TTM).

## 4. Root cause and contributing factors

Explain the mechanism. Use "5 whys" or a causal tree, but stop at systemic causes, not at people.

- Trigger:
- Root cause(s):
- Contributing factors (missing guard rails, alerts, tests, docs):

## 5. Detection

- Which signal showed it first? Which alert fired, and how long after impact started?
- Which signal SHOULD have fired earlier, and why did it not (missing, threshold, routing)?

## 6. Response

- What went well (tools, runbooks, people's coordination)?
- What was hard (missing access, dashboards, unclear ownership, noisy alerts)?
- Were runbooks accurate? Link the runbook and the changes needed.

## 7. Action items

Each item: concrete, owned, dated, tracked in the backlog. Prefer items that PREVENT a class of
problems over items that only detect them. Avoid "be more careful".

| # | Action | Type (prevent / detect / mitigate / process) | Owner | Due | Ticket |
|---|---|---|---|---|---|
| 1 | | | | | |
| 2 | | | | | |

## 8. Lessons learned

What would we tell another team so they do not repeat this?

## 9. Supporting material

Links to dashboards (with time range), traces, log queries, alerts, chat channel export, PRs.
