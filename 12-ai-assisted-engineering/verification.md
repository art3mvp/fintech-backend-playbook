# Verification: the core senior skill

Back to [README](README.md). Checklist: [`snippets/checklists/ai-generated-code-review.md`](snippets/checklists/ai-generated-code-review.md). Corrected code: [`snippets/java/`](snippets/java/).

## 1. Why AI output needs a different kind of review

Human bugs and AI bugs look different:

| Human-written draft | AI-written draft |
| --- | --- |
| Inconsistent naming, rough edges, obviously unfinished parts | Clean, consistent, well-commented, looks finished |
| Author knows the system, misses generic things | Knows generic things, misses the system (our conventions, our failure modes) |
| Uncertainty is visible ("TODO", questions in the PR) | Uncertainty is invisible: invented APIs read as confidently as real ones |
| Small diffs | Large diffs, because generating code is free |

The danger is that polish triggers trust. Reviewers skim fluent code. The answer is not "review harder" in general, but **a pipeline where machines check what machines are good at and the human focuses on what only a human with domain knowledge can check.**

## 2. The verification pipeline

```mermaid
flowchart LR
    S[Spec + acceptance tests<br/>written/reviewed by human] --> I[Agent implements]
    I --> L1[Compile, unit tests,<br/>formatter, linters<br/>in the agent loop]
    L1 --> D[Human reads full diff<br/>+ checklist]
    D --> CI[CI: full tests, integration<br/>tests with Testcontainers,<br/>SAST, SCA, secrets, licences]
    CI --> MU[Mutation testing on<br/>changed classes]
    MU --> P[Perf check on hot paths]
    P --> R[Peer review<br/>+ optional AI reviewer]
    R --> M[Merge, owner accountable]
```

### 2.1 Tests first

- Write the acceptance tests from the spec (or have the agent draft them and review them hard) **before** trusting the implementation.
- Watch each new test fail without the change. A test that passes before and after proves nothing.
- Tests must assert outcomes (state, events published, response body), not interactions only (`verify(mock).save(any())`).
- Tell the agent explicitly: "if a test disagrees with the implementation, stop and report; do not edit the test". Agents under pressure to make things green will change assertions.

### 2.2 Read the diff

Read every line, in the PR view, not in the agent's summary. Questions per hunk:

- Why does this line exist? Did I ask for it?
- What did it change outside the scope (formatting, renamed method, "small improvement")?
- What did it delete? Deleted checks and deleted tests are the most dangerous lines in an AI diff.
- Are there new dependencies, new config properties, new annotations I do not recognise? Look each one up.

Ask for small commits so the diff is reviewable. A 2,000-line diff will not be reviewed properly by anyone; refuse it.

### 2.3 Static analysis

Compiler warnings as errors in CI, Error Prone or SpotBugs, Checkstyle/Spotless, Sonar quality gate. These catch: ignored return values, `BigDecimal.equals` misuse, unclosed resources, null dereferences, `double` comparisons, unused variables from abandoned attempts.

### 2.4 Security scanning

- **SAST** (e.g. Semgrep, CodeQL, Sonar security rules): injection, path traversal, weak crypto, hard-coded credentials, unsafe deserialisation.
- **SCA / dependency scanning** (e.g. OWASP Dependency-Check, Snyk, GitHub Dependabot/dependency review): known CVEs, licences, and **whether the package exists in our approved registry at all**.
- **Secret scanning** (e.g. gitleaks, GitHub secret scanning) pre-commit and in CI.
- Container/IaC scanning if the agent touched Dockerfiles or Terraform.

### 2.5 Mutation testing

Coverage tells you code was executed; mutation testing tells you the tests would notice if it were wrong. PIT mutates bytecode (flips `>=` to `>`, removes calls, returns null/zero) and re-runs tests. A surviving mutant in `FeeCalculator` means no test checks that boundary. Run it on the changed classes of AI-assisted PRs, not the whole codebase on every build (it is slow). Configuration: [`snippets/java/pom.xml`](snippets/java/pom.xml).

### 2.6 Behavioural and performance checks

- **Concurrency**: any shared mutable state (balances, positions, order status) needs a real concurrent test against a real database. Mocks cannot find races. See [`CashReservationConcurrencyIT`](snippets/java/src/test/java/com/acme/invest/portfolio/cash/CashReservationConcurrencyIT.java).
- **Integration**: Testcontainers for Postgres and Kafka; redelivery tests for consumers.
- **Performance**: `EXPLAIN` new queries (missing index, sequential scan on `orders`), look for N+1 (a query inside a loop or a lazy JPA collection in a stream), unbounded queries (no `LIMIT`), large allocations in hot paths, synchronous calls added inside a Kafka listener. For hot paths, a JMH microbenchmark or a load test before and after.

### 2.7 Human review with a checklist

The checklist in [`snippets/checklists/ai-generated-code-review.md`](snippets/checklists/ai-generated-code-review.md) covers the categories where AI output is most often wrong:

| Category | What to look for |
| --- | --- |
| Hallucinated APIs | Methods, annotations, config properties or CLI flags that do not exist in our version. Compile catches some; config properties fail silently (Spring ignores unknown properties) |
| Concurrency | Check-then-act, read-modify-write in Java instead of the DB, non-thread-safe singletons, `@Transactional` on private methods or self-invocation (proxy not applied) |
| Idempotency | Consumers and POST endpoints that are not safe under retry/redelivery |
| Edge cases | Zero, negative, null, empty, max values, currency with 0 or 3 decimals, partial fills, time zones, DST, holidays |
| Error handling | Swallowed exceptions, catch `Exception`, retry on non-retryable errors, missing DLT, wrong HTTP status |
| Over-engineering | New interfaces with one implementation, factories, generic frameworks nobody asked for |
| Insecure defaults | `permitAll()`, CORS `*`, disabled TLS verification, logging request bodies with personal data, missing authorisation check (account A reading account B's orders) |
| Licence / provenance | Large verbatim-looking blocks, copied headers from other projects, new dependencies with incompatible licences |
| Tests | Asserting nothing, asserting mocks, testing the implementation instead of the spec, tests modified to pass |

## 3. Plausible-but-wrong examples (Acme Invest)

Each example shows what an agent plausibly produces from a weak prompt, why it is wrong, how you would catch it, and the corrected version (full files in [`snippets/java/`](snippets/java/); the corrected main sources were compile-checked with JDK 21 against API stubs).

### Example 1: `double` for money

Prompt: "Add a fee calculation: 0.1% of notional, minimum 1 EUR."

```java
// AI draft: compiles, looks reasonable, passes a happy-path test
public class FeeCalculator {
    public double calculateFee(int quantity, double price) {
        double notional = quantity * price;
        double fee = notional * 0.001;
        if (fee < 1.0) {
            fee = 1.0;                                   // currency? assumes EUR everywhere
        }
        return Math.round(fee * 100) / 100.0;            // HALF_UP on a binary approximation
    }
}
```

What is wrong:

- `double` cannot represent most decimal fractions. `1.005 * 100` is `100.49999999999999`; adding `0.01` a million times gives `10000.000000171856` (both checked on JDK 21). On a broker's ledger these differences become reconciliation breaks.
- Rounding mode is implicit (`Math.round` is half-up) instead of the one in the fee schedule; for `1000 x 12.345` the draft returns `12.35` where the spec's HALF_EVEN gives `12.34`.
- No currency: the minimum is "1.0 of something"; JPY has 0 decimals, so rounding to 2 places is wrong.
- `int quantity` cannot represent fractional shares; a fee of `1.2345678901E8` prints in scientific notation into a statement.

How you catch it: the domain checklist ("money is `Money(BigDecimal, Currency)`"), a spec-driven parameterised test with boundary and JPY cases, a static-analysis rule banning `double` in `..fees..` and `..money..` packages (ArchUnit or a custom rule).

Corrected: [`Money.java`](snippets/java/src/main/java/com/acme/invest/common/money/Money.java), [`FeeCalculator.java`](snippets/java/src/main/java/com/acme/invest/order/fees/FeeCalculator.java), [`FeeCalculatorTest.java`](snippets/java/src/test/java/com/acme/invest/order/fees/FeeCalculatorTest.java).

```java
public Money feeFor(BigDecimal quantity, Money price) {
    if (quantity.signum() <= 0) throw new IllegalArgumentException("quantity must be > 0");
    Money minimum = minimumFees.get(price.currency());
    if (minimum == null) throw new IllegalArgumentException("No minimum fee configured for " + price.currency());
    Money notional = price.times(quantity);                    // exact
    Money proportional = notional.times(rate);                 // exact
    return proportional.max(minimum).roundedToMinorUnits();    // HALF_EVEN, currency minor units, once
}
```

### Example 2: non-idempotent Kafka consumer

Prompt: "In portfolio-service, consume `executions.v1` and update the position."

```java
// AI draft
@KafkaListener(topics = "executions.v1", groupId = "portfolio-service")
public void onExecution(ExecutionEvent event) {
    Position p = positionRepository.findByAccountIdAndIsin(event.accountId(), event.isin())
            .orElse(new Position(event.accountId(), event.isin(), BigDecimal.ZERO));
    p.setQuantity(p.getQuantity().add(event.signedQuantity()));   // read-modify-write in Java
    positionRepository.save(p);
}
```

What is wrong:

- Kafka delivers at least once. A consumer-group rebalance or a crash after the DB write but before the offset commit redelivers the record, and the fill is applied twice. The position is now larger than what the customer bought. This is the incident in the debugging prompt in [prompting.md](prompting.md).
- Read-modify-write in Java: two fills for the same position processed concurrently (e.g. after a rebalance, or two partitions if the key is not the account) can overwrite each other: a lost update.
- No transaction boundary is declared, so "has this been processed" cannot be tied to "position updated".

How you catch it: checklist question "what happens if this record is delivered twice?"; an integration test that publishes the same record twice (or seeks back the offset) and asserts the position once; ADR 0007 referenced in `AGENTS.md`.

Corrected ([`ExecutionEventConsumer.java`](snippets/java/src/main/java/com/acme/invest/portfolio/execution/ExecutionEventConsumer.java), [`PositionRepository.java`](snippets/java/src/main/java/com/acme/invest/portfolio/execution/PositionRepository.java), [`V1__...sql`](snippets/java/src/main/resources/db/migration/V1__portfolio_cash_and_idempotency.sql)):

```java
@KafkaListener(topics = "executions.v1", groupId = "portfolio-service")
@Transactional
public void onExecution(ConsumerRecord<String, ExecutionEvent> record) {
    ExecutionEvent event = record.value();
    int inserted = jdbc.update("""
            INSERT INTO processed_events (consumer, event_id, processed_at)
            VALUES ('portfolio-execution', ?, now())
            ON CONFLICT (consumer, event_id) DO NOTHING
            """, event.executionId());
    if (inserted == 0) {
        return;                         // duplicate: already applied in an earlier transaction
    }
    positions.applyFill(event.accountId(), event.isin(), event.signedQuantity()); // atomic SQL upsert
}
```

Trade-off to mention: the `processed_events` table grows and needs a retention job longer than any possible redelivery/replay window. Alternative when the position row itself can carry it: store the last applied sequence number per position and reject older ones (requires ordered, per-key sequence numbers from execution-service).

### Example 3: check-then-act race on the cash balance

Prompt: "Before routing a BUY order, reserve the cash; reject if insufficient."

```java
// AI draft
@Transactional
public void reserve(UUID accountId, BigDecimal amount) {
    BigDecimal available = jdbc.queryForObject(
            "SELECT available FROM cash_balances WHERE account_id = ?", BigDecimal.class, accountId);
    if (available.compareTo(amount) < 0) {
        throw new InsufficientFundsException();
    }
    jdbc.update("UPDATE cash_balances SET available = ?, reserved = reserved + ? WHERE account_id = ?",
            available.subtract(amount), amount, accountId);       // writes a value computed from a stale read
}
```

What is wrong:

- `@Transactional` does not make this safe. At READ COMMITTED (the PostgreSQL default), two transactions can both read 1,000, both pass the check, and both write. The second write is based on a stale read: one reservation is lost from `available`, or the account is over-reserved, depending on the exact SQL.
- No currency in the key; no idempotency: a client retry of the same order reserves twice.
- The single-threaded unit test with a mocked `JdbcTemplate` passes. Only a concurrent test against a real database fails.

How you catch it: checklist pattern "read, decide in Java, write" on shared state; a concurrent integration test ([`CashReservationConcurrencyIT`](snippets/java/src/test/java/com/acme/invest/portfolio/cash/CashReservationConcurrencyIT.java)) that fires 20 reservations at once and asserts exactly 10 succeed and `available` is never negative.

Corrected ([`CashReservationService.java`](snippets/java/src/main/java/com/acme/invest/portfolio/cash/CashReservationService.java)): make check and act one atomic statement and let the row lock serialise them.

```java
int updated = jdbc.update("""
        UPDATE cash_balances
           SET available = available - ?, reserved = reserved + ?, version = version + 1
         WHERE account_id = ? AND currency = ? AND available >= ?
        """, amount.amount(), amount.amount(), accountId, amount.currency().getCurrencyCode(), amount.amount());
if (updated == 0) {
    throw new InsufficientFundsException(accountId, amount);
}
```

Plus a `CHECK (available >= 0)` constraint as the last line of defence and an idempotency row per `order_id`. Alternatives: `SELECT ... FOR UPDATE` (pessimistic, explicit lock, fine at this scale) or optimistic locking with a `version` column and retry (better when contention is low). The conditional update is the simplest correct option because it needs no retry loop.

### Example 4: SQL injection via string concatenation

Prompt: "Add an endpoint to search a customer's orders by ISIN and status with sorting."

```java
// AI draft
public List<OrderRow> search(String accountId, String isin, String status, String sortBy) {
    String sql = "SELECT * FROM orders WHERE account_id = '" + accountId + "'"
            + (isin != null ? " AND isin = '" + isin + "'" : "")
            + (status != null ? " AND status = '" + status + "'" : "")
            + " ORDER BY " + sortBy;                    // straight from the query string
    return jdbcTemplate.query(sql, rowMapper);
}
```

What is wrong:

- Classic injection: `isin = "x' OR '1'='1"` returns every customer's orders; `sortBy` can carry arbitrary SQL. In a broker this is a data breach and a regulatory notification.
- `accountId` taken from a request parameter instead of the authenticated principal: broken object-level authorisation even without injection.
- `SELECT *` and no `LIMIT`: unbounded result sets, schema changes leak into the API.

How you catch it: SAST flags string-concatenated SQL; checklist "where does every value in this query come from?"; a test with a malicious ISIN; an authorisation test that account A cannot see account B's orders.

Corrected ([`OrderSearchRepository.java`](snippets/java/src/main/java/com/acme/invest/order/query/OrderSearchRepository.java)): bind every value as a named parameter; map the sort field from an enum to a fixed allow-list (identifiers cannot be bound); account ID only from the security context; bounded page size.

```java
sql.append(" ORDER BY ").append(SORT_COLUMNS.get(sort)).append(descending ? " DESC" : " ASC");
sql.append(" LIMIT :limit");
params.addValue("limit", Math.min(Math.max(pageSize, 1), MAX_PAGE_SIZE));
return jdbc.query(sql.toString(), params, ROW_MAPPER);
```

### Example 5: catching and swallowing exceptions

Prompt: "Make the execution consumer robust; it should not crash on errors."

```java
// AI draft: "robust"
@KafkaListener(topics = "executions.v1", groupId = "portfolio-service")
public void onExecution(ExecutionEvent event) {
    try {
        positionService.applyFill(event);
    } catch (Exception e) {
        log.error("Failed to process execution: " + event, e);   // logs the full payload
    }
}
```

What is wrong:

- The listener returns normally, so the container commits the offset. A fill that failed because the database was briefly unavailable is **gone**: the position is wrong and nothing retries it. "Robust" was implemented as "silent data loss".
- `catch (Exception e)` treats a transient DB timeout and a permanently malformed event the same way.
- Logging the whole event can write account and trade details into logs with wider access than the database (personal and confidential data in logs).

How you catch it: checklist item "every catch block either rethrows, handles a specific expected case, or routes to a DLT"; a test that makes the repository throw once and asserts the fill is eventually applied; a test that a poison message lands on the DLT.

Corrected ([`KafkaErrorHandlingConfig.java`](snippets/java/src/main/java/com/acme/invest/portfolio/config/KafkaErrorHandlingConfig.java) and the consumer above): no catch in the listener; a container-level `DefaultErrorHandler` retries with backoff, sends to `executions.v1.dlt` after retries or immediately for non-retryable exceptions, with an alert on DLT traffic and a runbook for replay.

```java
var recoverer = new DeadLetterPublishingRecoverer(template,
        (record, ex) -> new TopicPartition(record.topic() + ".dlt", -1));
var handler = new DefaultErrorHandler(recoverer, new FixedBackOff(1_000L, 3L));
handler.addNotRetryableExceptions(IllegalArgumentException.class);
```

### Bonus: the test that asserts nothing

```java
// AI draft: 100% line coverage of FeeCalculator, catches nothing
@Test
void testCalculateFee() {
    FeeCalculator calc = new FeeCalculator(new BigDecimal("0.001"), Map.of(EUR, Money.of("1.00", "EUR")));
    Money fee = calc.feeFor(BigDecimal.TEN, Money.of("100.00", "EUR"));
    assertNotNull(fee);                    // any non-null value passes
}
```

PIT would show almost every mutant surviving (change `max` to `min`, remove rounding, flip the quantity check). Compare with [`FeeCalculatorTest`](snippets/java/src/test/java/com/acme/invest/order/fees/FeeCalculatorTest.java), written from the spec with boundaries.

## 4. Verifying non-code output

- **Explanations of existing code**: check the claims by reading the referenced lines; agents confidently describe behaviour that a method's name suggests rather than what it does.
- **Root-cause analyses**: require evidence (log line, code line, diff) for each claim; ask for alternative hypotheses.
- **Documentation**: every command in a runbook must be run once by a human in a safe environment before the runbook is trusted.
- **Config** (Kubernetes, Terraform, Spring properties): validate with the tool (`terraform validate/plan`, schema validation, Spring's configuration metadata); unknown keys are often silently ignored.

## 5. What to say in the interview

"I treat AI output as a draft from a fast junior who has never seen production. I make correctness cheap to check: tests from the spec that I've seen fail, small diffs, static and security analysis and mutation testing in CI. Then I spend my own attention where machines can't help: money semantics, idempotency, concurrency, authorisation and failure handling. Those are exactly the places where generated code is most often plausible but wrong."
