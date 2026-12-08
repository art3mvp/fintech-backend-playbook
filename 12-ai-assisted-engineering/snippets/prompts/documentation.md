# Documentation from named sources

Write `<docs/path/file.md>` for <audience, e.g. the on-call engineer at 3 a.m. / a new team member / an API consumer>.

**Sources - use only these, cite file paths**:
- <path 1>
- <path 2>
- <ADR / postmortem / alert rule>

**Structure**:
<sections, e.g. what the alert means; impact; first 5 minutes (read-only checks); decision tree;
safe mitigations; escalation by role; what NOT to do>

**Rules**:
- Max <length>.
- Every command must appear in the sources or be marked "TODO: verify before use".
- If information is missing from the sources, write "TODO: confirm" instead of guessing.
- Roles, not people's names. No hostnames with credentials, no customer data.

**Output**: the file, plus a list of TODOs for a human to confirm.
