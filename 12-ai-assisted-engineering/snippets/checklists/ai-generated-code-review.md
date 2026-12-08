# Review checklist for AI-generated (or AI-assisted) code

Use on every AI-assisted PR. Machines check formatting, compilation and known vulnerability
patterns; this list is for what needs a human with domain knowledge. Skip sections that do not apply.

## 0. Scope and size
- [ ] The diff does what the ticket asked and nothing else (no drive-by renames, "improvements", deleted checks).
- [ ] Small enough to review properly (rule of thumb: a few hundred changed lines; otherwise split).
- [ ] Every deleted test or assertion is justified.

## 1. Does it exist? (hallucinations)
- [ ] Every new library method, annotation and class exists in the version we use (compile is not enough for reflection/config).
- [ ] Every new config property is real (Spring ignores unknown properties silently) and bound where expected.
- [ ] Every new dependency exists in the internal registry, has an acceptable licence, is maintained, and was approved.
- [ ] CLI flags and commands in scripts/runbooks were actually run once.

## 2. Money and numbers
- [ ] `Money(BigDecimal, Currency)`; no `double`/`float`; `new BigDecimal(String)` not `new BigDecimal(double)`.
- [ ] Rounding mode and scale explicit, applied once at the right boundary, per currency minor units.
- [ ] `compareTo` / `isEqualByComparingTo`, not `equals`, for value comparison.
- [ ] No implicit currency conversion; FX comes from pricing-service with a timestamped rate.
- [ ] Quantities support fractions where the product allows them; no int overflow.

## 3. State, concurrency, idempotency
- [ ] No check-then-act or read-modify-write on shared state in Java; atomic SQL or optimistic locking.
- [ ] `@Transactional` is on a public method called through the proxy (not private, not self-invoked).
- [ ] Kafka consumers are safe under redelivery (inbox / idempotency key); POST endpoints honour `Idempotency-Key`.
- [ ] Events published via the outbox, not inside a DB transaction with `KafkaTemplate`.
- [ ] Shared mutable fields in singletons are thread-safe or absent.
- [ ] There is a real concurrency/redelivery test for any of the above.

## 4. Edge cases
- [ ] Null, empty, zero, negative, maximum values.
- [ ] Order states: every transition allowed by ADR 0004 and no other; partial fills.
- [ ] Time: UTC storage, `Instant`/`OffsetDateTime`, DST, market holidays, end-of-day cut-offs.
- [ ] Currencies with 0 or 3 decimals (JPY, KWD).
- [ ] Pagination and unbounded queries (`LIMIT`).

## 5. Error handling and resilience
- [ ] No swallowed exceptions; no `catch (Exception)` without a specific reason.
- [ ] Transient vs permanent errors classified; retries with backoff only on transient; DLT for poison messages.
- [ ] Timeouts on every outbound call; no blocking call added inside a hot listener without thought.
- [ ] Correct HTTP status / problem+json type for each failure.

## 6. Security and data protection
- [ ] AuthZ: `accountId` from the principal; object-level checks (account A cannot see/cancel B's orders).
- [ ] All SQL parameters bound; identifiers from allow-lists; no string-built queries, paths or commands.
- [ ] No secrets, tokens, internal hostnames or real-looking customer data in code, config, tests or fixtures.
- [ ] No personal data or full payloads in logs, exceptions or metrics labels.
- [ ] No insecure defaults: `permitAll`, CORS `*`, disabled TLS verification, debug endpoints, verbose errors to clients.
- [ ] Input validation at the boundary (Bean Validation), including sizes and formats (ISIN, currency).

## 7. Design and over-engineering
- [ ] No new abstractions with a single implementation "for the future", no factories/strategies nobody needs.
- [ ] Follows existing patterns in the service (look at the neighbour class, not at the internet).
- [ ] Domain stays free of framework imports.

## 8. Tests
- [ ] Tests come from the spec/ticket, not from reading the implementation.
- [ ] Each new test fails without the change.
- [ ] Assertions on outcomes, not only `verify(mock)`; no `assertNotNull` as the only assertion.
- [ ] No test was weakened or changed to make the build green without explanation.
- [ ] Mutation testing on changed classes shows no important surviving mutants.

## 9. Performance
- [ ] New queries have supporting indexes; `EXPLAIN` checked for hot paths.
- [ ] No N+1 (queries in loops, lazy collections in streams).
- [ ] No large allocations or unbounded collections per request/event.

## 10. Provenance and docs
- [ ] No large verbatim-looking blocks from external sources, no foreign licence headers.
- [ ] API specs, ADRs, runbooks updated where behaviour changed.
- [ ] PR template AI section filled in honestly.
