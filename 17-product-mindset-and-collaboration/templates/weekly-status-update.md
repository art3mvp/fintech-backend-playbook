# Weekly status update

> Template. Same day, same channel, same format every week. Readable in under one minute.
> Lead with the status and the asks; details go below or in links.

```
<Project / feature> - week of <date>
Status: GREEN | AMBER | RED - <one sentence why>
Target: <milestone and date / range>   (changed? yes/no - if yes, why)

Done this week (outcomes, not tickets)
- ...

Next week
- ...

Risks / issues
- <risk> - impact - mitigation - owner

Decisions / help needed
- <what> from <whom> by <date>

Metrics (if launched)
- <success metric>: <value> (target <...>) | <guardrail>: <value>

Links: board | RFC | dashboard
```

Example (illustrative):

```
Recurring investments - week of 10 March
Status: AMBER - fractional orders are limited to 18 of the 25 planned ETFs; launch scope needs a decision.
Target: internal pilot 24 March, customer rollout from 7 April (range unchanged, 9-12 weeks).

Done this week
- Plans can be created and executed end to end in staging (monthly, EUR).
- Spike result: execution venue supports fractional quantities for 18/25 ETFs.

Next week
- Skip + notify on insufficient cash; support view of plan history.

Risks / issues
- Compliance disclosure wording not received yet - blocks customer rollout - reminder sent, follow-up Tue - <PO>.

Decisions / help needed
- PO: launch with the 18 supported ETFs or wait for the venue to add the rest? Needed by Fri 14 March.

Links: board | RFC-031 | staging dashboard
```

Colour meaning (agree it with your stakeholders):
- **GREEN**: on track for the target within the agreed range.
- **AMBER**: at risk; a decision or help can still bring it back.
- **RED**: target will be missed without a change of scope, date or resources.
