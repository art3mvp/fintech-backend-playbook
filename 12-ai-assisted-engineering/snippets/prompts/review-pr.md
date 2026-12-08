# Independent PR review

Review `git diff main...<branch>` (PR <number>) as a senior reviewer at a regulated broker.
You did not write this code; assume it may be wrong. Read-only.

Context: ticket <ID>; relevant ADRs <list>; the review checklist in `docs/checklists/ai-generated-code-review.md`.

Focus in this order:
1. Correctness against the ticket and <ADR> (state transitions, business rules).
2. Money: types, rounding, currency.
3. Idempotency and concurrency: retries, redelivery, concurrent updates.
4. Security: authorisation (object level), injection, input validation, personal data in logs, secrets.
5. Error handling: swallowed exceptions, retry classification, DLT.
6. Tests: do they fail without the change? Do they assert outcomes?
7. Performance of new queries.

Ignore formatting (Spotless) and naming preferences.

Output a table: severity (blocker/major/minor) | file:line | problem | concrete failure scenario | suggested fix.
Only include findings you can tie to a concrete scenario. If nothing is blocker or major, say so.
