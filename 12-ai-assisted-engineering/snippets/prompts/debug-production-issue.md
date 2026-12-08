# Debug a production issue (diagnosis first, read-only)

> Before using this template: sanitise every log line. Replace account IDs, names, IBANs, emails and
> order IDs with placeholders (ACC-1, ORD-1). If you cannot sanitise it, do not paste it.

**Symptom**: <what is wrong, since when, how many affected (approximate), which alert>

**Timeline**: <deploys, config changes, incidents, rebalances around the start time>

**Evidence (sanitised)**:
- <log lines / metrics / error messages>
- <what reconciliation or dashboards show>

**Code and changes**:
- Suspected components: <Class.method>
- Recent diff: `git diff <last-good-tag>..<bad-tag> -- <module>/`

**Task** - do NOT write a fix yet:
1. Most likely root cause, with evidence from code, diff and the data above.
2. Alternative hypotheses, and for each: what would confirm or rule it out.
3. A failing test that reproduces the issue (synthetic data).
4. Proposed fix, and SEPARATELY a proposed data-repair approach with its risks.
5. What monitoring or test would have caught this earlier.

**Constraints**: read-only. Do not run anything against any environment. Do not access production data.
