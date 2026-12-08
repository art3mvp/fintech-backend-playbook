# 10 - Multi-currency and localization

> Building Acme Invest for several countries, currencies and languages at once. It is listed as a
> "nice to have", but a payments background makes it a strong differentiator: in payments, one lost
> cent or a wrong business day is an incident. Use that experience in the interview.

## What you must be able to say

1. Money is `BigDecimal` + ISO 4217 currency in an immutable `Money` value object. Its scale is normalised to the currency's minor units, it never rounds silently, and it refuses arithmetic across currencies. Never `double`.
2. An FX rate is a two-way quote (bid/ask) on a BASE/QUOTE pair, with a source and a timestamp. Every conversion stores the snapshot id and the exact rate it applied, rounds once at the end, and follows a documented rounding policy.
3. Store instants in UTC. Business dates (trade date, settlement date, tax year, statement day) are local dates in a specific zone: the venue's, the currency's or the booking country's. Settlement counts business days on a joint holiday calendar.
4. Locale, language, country of residence, currency and time zone are independent. The API sends codes and machine values. Clients (or MessageSource for e-mails and PDFs) turn them into localized text using CLDR data.
5. Country is a first-class dimension in config, data, events and deployment: per-country configuration plus a strategy per market for product rules, tax wrappers, KYC and data residency, all tested as a locale × currency × country matrix.

---

## Contents

1. [The independent dimensions](#1-the-independent-dimensions)
2. [Money modelling](#2-money-modelling)
3. [FX: rates, conversion, valuation and P&L](#3-fx-rates-conversion-valuation-and-pl)
4. [Time: instants, local dates, calendars, settlement](#4-time-instants-local-dates-calendars-settlement)
5. [i18n and l10n](#5-i18n-and-l10n)
6. [Multi-country architecture](#6-multi-country-architecture)
7. [Snippet index](#7-snippet-index)
8. [Common mistakes / red flags](#8-common-mistakes--red-flags)
9. [Interview questions](#9-interview-questions)
10. [Explain it in 60 seconds](#10-explain-it-in-60-seconds)

---

## 1. The independent dimensions

Take one customer: a German speaker who lives in Spain and holds a US stock bought on NYSE. They use the app in English while on holiday in Tokyo. Every dimension below takes a different value:

| Dimension | Example value | What it drives | Where it lives |
|---|---|---|---|
| UI language | `en` | Which translation of texts | User profile / `Accept-Language` |
| Formatting locale | `de-DE` (they like German number format) | Decimal and grouping separators, date order | User profile, defaults to the device |
| Country of residence | `ES` | Products offered, tax rules, KYC documents, regulator, data region | Account (KYC-verified, changes are a process) |
| Account / base currency | `EUR` | Reporting currency, default cash wallet | Account |
| Instrument currency | `USD` | Price and consideration of that trade | Instrument master data |
| Venue time zone | `America/New_York` | Trading sessions, trade date | Venue (MIC) reference data |
| Statement zone | `Europe/Madrid` | "End of day", monthly statements, tax year boundaries | Booking country config |
| Display time zone | `Asia/Tokyo` | How timestamps are shown right now | Device |

```mermaid
flowchart LR
    U[User profile] -->|language| T[Translations]
    U -->|formatting locale| F[Number/date format]
    D[Device] -->|time zone| Z[Displayed times]
    A[Account] -->|country of residence| R[Market rules: products, tax, KYC, data region]
    A -->|base currency| V[Valuation / reporting currency]
    I[Instrument] -->|trading currency| P[Prices, consideration]
    I -->|venue MIC| C[Sessions, holidays, trade date]
    B[Booking country] -->|statement zone| S[End of day, statements, tax year]
```

The classic bug is deriving one of these from another, for example "locale is `es-ES`, so the currency is EUR and the country is Spain". Every arrow above is a separate field. `Locale` in Java is only about language and formatting conventions. It is NOT the user's country of residence and NOT their currency.

---

## 2. Money modelling

### 2.1 Why not `double`

`double` is binary floating point. Most decimal fractions (0.1, 0.2, 0.01) have no exact binary representation, so errors appear and pile up:

```text
0.1 + 0.2                 -> 0.30000000000000004
new BigDecimal(0.1)       -> 0.1000000000000000055511151231257827021181583404541015625
BigDecimal.valueOf(0.1)   -> 0.1        (goes through Double.toString, so it "looks" right)
```

(Real JDK 21 output.) The question is not whether the error is small. Money must reconcile exactly: ledger debits must equal credits, a statement must equal the sum of its lines, and an amount must match the bank's to the cent. Floating point also loses integer precision above 2^53, which matters for amounts in minor units of high-nominal currencies and for JavaScript clients (see the JSON section).

### 2.2 `BigDecimal` rules and traps

A `BigDecimal` is an unscaled integer plus a **scale**: `10.50` = 1050 × 10^-2. Its **precision** is the number of significant digits (`123.456` has precision 6, scale 3).

| Trap | What happens | Rule |
|---|---|---|
| `new BigDecimal(0.1)` | Exact binary value of the double: 0.1000000000000000055... | Build from `String` or `BigDecimal.valueOf(long, scale)`. Never from a double literal. |
| `equals` vs `compareTo` | `2.0.equals(2.00)` is **false** (scale differs). `compareTo` is 0 | Use `compareTo` for numeric equality, or normalise the scale (what `Money` does) |
| Hash-based collections | `HashSet` holds both `1.0` and `1.00`. `TreeSet` (uses `compareTo`) holds one | Never key a `HashMap` by raw `BigDecimal` with mixed scales |
| `divide` without context | `1 / 3` throws `ArithmeticException: Non-terminating decimal expansion` | Always pass a scale + `RoundingMode` or a `MathContext` |
| `stripTrailingZeros()` | `100` becomes `1E+2` with scale **-2**. `toString()` prints `1E+2` | Use `toPlainString()` for output. Do not store stripped values as-is |
| `setScale(n)` without mode | Throws if rounding is needed (fine as an assertion) | Pass a mode, or `UNNECESSARY` to assert exactness |
| `RoundingMode.HALF_UP` vs `HALF_EVEN` | 2.345 -> 2.35 (HALF_UP) vs 2.34 (HALF_EVEN, "banker's") | HALF_EVEN cancels out bias over many operations. Choose per use case and document it |
| Negative numbers | HALF_UP rounds -2.345 to -2.35 (away from zero). `FLOOR` goes to -infinity | Test rounding with negative amounts (refunds, losses, fees reversed) |
| `MathContext` vs scale | `MathContext(16)` limits **significant digits**, not decimals | Use a MathContext for rates (relative precision) and a scale for money (absolute precision) |

All of these are asserted in [`MoneyTest`](snippets/src/test/java/com/acme/invest/money/MoneyTest.java).

### 2.3 ISO 4217 and minor units

ISO 4217 defines the three-letter codes (and numeric codes) and the number of **minor units** per currency. `java.util.Currency.getDefaultFractionDigits()` exposes them (real JDK 21 values):

| Code | Minor units | Note |
|---|---|---|
| EUR, USD, GBP, CHF, SEK | 2 | The "normal" case people assume everywhere |
| JPY, ISK | 0 | `JPY 1500` has no cents. `1500.5 JPY` is invalid, not "rounded on display" |
| KWD, BHD | 3 | `KWD 1.250`. A UI that hard-codes 2 decimals loses money |
| CLF | 4 | Chilean unit of account. Shows the field is not limited to 0..3 |
| HUF | 2 (ISO) | ISO says 2, but cash practice has no fractional coins. Cash rounding is a separate rule |
| XAU, XDR | -1 | Not cash (gold, SDR). `Money` rejects them |

Also: CHF **cash** payments round to 0.05, which is a different rule from the currency's minor unit. Minor units come from reference data, never from `if (currency == JPY)`. Currency codes also change over time (Croatia replaced HRK with EUR in 2023), so keep the code on historical records.

### 2.4 The `Money` value object

[`Money.java`](snippets/src/main/java/com/acme/invest/money/Money.java) is a `record(BigDecimal amount, Currency currency)` with these decisions:

- **Scale normalised in the compact constructor** to the currency's minor units. `Money.of("10.5","EUR")` equals `Money.of("10.500","EUR")`, so the record's generated `equals` and `hashCode` (scale-sensitive `BigDecimal.equals`) behave numerically.
- **No silent rounding.** `Money.of("10.005","EUR")` throws. The only rounding factory takes a `RoundingMode` argument, so every rounding site in the code base can be found with grep and reviewed.
- **Currency-safe arithmetic.** `plus`, `minus` and `compareTo` throw `CurrencyMismatchException` across currencies. `Money` never converts.
- **`times(long)` is exact. `times(BigDecimal, RoundingMode)`** is the only multiplication that can need rounding (fees, rates, fractional quantities).
- **Minor units:** `ofMinor(1050, EUR)` = 10.50, `ofMinor(1050, JPY)` = 1050, `ofMinor(1050, KWD)` = 1.050. `toMinorUnits()` uses `longValueExact()`, which throws instead of overflowing.
- **Comparison is only within a currency.** "Is EUR 10 more than USD 10?" has no answer without a rate and a timestamp.
- `toString()` returns `EUR 10.50`, for logs. Users never see it. They get a locale-aware formatter.

**Money vs price.** A share can be quoted as `189.4567 USD` and a fund NAV with 6 decimals. Prices therefore stay as `BigDecimal` + currency with their own precision. They become `Money` only after `qty × price` with one explicit rounding (see `PortfolioValuation.Position`). Modelling prices as `Money` would force a rounding too early.

### 2.5 Allocation without losing cents (largest remainder)

Splitting EUR 100.00 three ways by rounding each share gives 33.33 × 3 = 99.99, so a cent disappears. This comes up in fee splits, dividend distribution across sub-accounts, savings-plan amounts spread over ETFs by target weight, and pro-rata partial fills.

Largest remainder method (`Money.allocate`):

1. Work in minor units on the absolute value: 10000 cents.
2. Take each share's floor: `floor(total × w_i / Σw)`, using `divideAndRemainder`, so there is no rounding at all.
3. `leftover = total − Σfloors`, always fewer than n units.
4. Give one unit each to the `leftover` entries with the **largest remainders**. Break ties by index so the result is deterministic and the same on every replay.
5. Re-apply the sign, so -100.00 splits as the mirror image of +100.00.

Worked example from the tests: 10 cents split 1:2:4 gives exact shares 1.43 / 2.86 / 5.71 and floors 1 / 2 / 5 (8 cents). The 2 leftover cents go to the remainders .86 and .71, so the result is **0.01 / 0.03 / 0.06**. Giving them to "the first slots" would produce 0.02 / 0.03 / 0.05, which is worse. A property-style test checks that the parts always sum to the original for several amounts, currencies (JPY, KWD, negative EUR) and 1-7 ways.

### 2.6 JSR 354 / Moneta as an alternative

JSR 354 (Money and Currency API, `javax.money`) was finalised through the JCP in 2015, but it **never became part of the JDK**. Its reference implementation, **Moneta** (`org.javamoney:moneta`), is on Maven Central and its GitHub repo lists 1.4.5 as the latest release. Check the current state before adopting it: development is slow and it is a niche dependency.

| | Own `Money` record | JSR 354 / Moneta |
|---|---|---|
| Size | ~200 lines you fully understand | Large API (`MonetaryAmount`, `CurrencyUnit`, `MonetaryOperator`, rounding and conversion SPIs, formatting) |
| Semantics | Exactly your rules (no silent rounding, strict scale) | Generic: several amount types (`Money`, `FastMoney` on a `long`, `RoundedMoney`) with different behaviours to learn |
| FX | Your own, auditable `FxSnapshot` | Built-in providers (e.g. ECB feeds) that are convenient for demos and rarely acceptable as a regulated rate source |
| Interop | Map at the edges yourself | Jackson and JPA integrations exist as extra modules |

A reasonable interview position: "I'd write a small `Money` type, because the rules are business rules we must own and audit. I'd consider Moneta where many teams need a shared standard API, but I'd still wrap it."

### 2.7 Storing and transporting money

| Medium | Do | Why / caveat |
|---|---|---|
| SQL (Aurora PostgreSQL) | `amount NUMERIC(19,4)` + `currency CHAR(3)`. Never `FLOAT`/`REAL`/`money` type | One column scale fits every currency (≥ 3). NUMERIC is exact but **rounds silently** to the column scale on insert, so round in the app first. Postgres's `money` type depends on `lc_monetary` and holds one currency. See [`V10__multicurrency_money.sql`](snippets/src/main/resources/db/migration/V10__multicurrency_money.sql) |
| SQL alternative | `amount_minor BIGINT` + currency | Fast integer arithmetic, but the meaning depends on the currency (1050 = 10.50 EUR = 1050 JPY = 1.050 KWD), which trips up every ad-hoc query and BI tool |
| JPA | `@Embeddable` record + `@AttributeOverride` per column pair, `AttributeConverter<Currency,String>` | Records as embeddables are supported since Hibernate 6.2. See [`MoneyEmbeddable`](snippets/src/main/java/com/acme/invest/persistence/MoneyEmbeddable.java), [`CurrencyAttributeConverter`](snippets/src/main/java/com/acme/invest/persistence/CurrencyAttributeConverter.java) |
| DynamoDB | `N` if you need atomic `ADD`/`SET x = x + :d` on a balance, `S` if you need the exact text back | Numbers have up to 38 digits of precision and travel as strings, but **leading and trailing zeros are trimmed**: `1250.50` comes back as `1250.5`. Re-normalise with `Money` on read. See [`cash-balance-item.json`](snippets/src/main/resources/dynamodb/cash-balance-item.json) |
| JSON (REST, events) | `{"amount":"1250.50","currency":"EUR"}`, with the amount as a **string** | JavaScript and many parsers turn JSON numbers into doubles: precision is lost and integers above 2^53 corrupt. The string is exact everywhere. See [`MoneyJsonComponent`](snippets/src/main/java/com/acme/invest/json/MoneyJsonComponent.java) |
| Avro (`executions.v1`) | `bytes` + `logicalType: decimal` with precision/scale, plus a currency field | The scale is **fixed per field**, so pick the maximum you will ever need (8 for fractional quantities). The decimal carries no unit. See [`TradeExecuted.avsc`](snippets/src/main/avro/TradeExecuted.avsc) |
| Protobuf | `google.type.Money` (`currency_code`, `int64 units`, `int32 nanos`), or a decimal string | `units + nanos` gives 9 fraction digits, and the sign must match (EUR -1.75 = -1 / -750000000). The string form is easier to read. See [`money.proto`](snippets/src/main/proto/money.proto) |

Whatever the medium: **amount and currency always travel together**. A bare `"amount": 10.5` field with "the currency is implied by the account" breaks the day an account gets a second wallet.

---

## 3. FX: rates, conversion, valuation and P&L

### 3.1 Representing a rate

- **Pair `BASE/QUOTE`**: `EUR/USD 1.0850` means 1 EUR = 1.0850 USD. Market convention decides which currency is base (EUR/USD, GBP/USD, USD/JPY, EUR/GBP), so store the pair explicitly. Never "the rate for USD".
- **Two-way quote**: the **bid** is what the provider pays for 1 unit of base, and the **ask** is what it charges. A customer **selling base gets the bid**. A customer **buying base pays the ask**. **mid** = (bid + ask) / 2 is for indicative valuation only. **Spread** = ask − bid.
- **Inverse**: the sides **swap**. `USD/EUR bid = 1 / EUR/USD ask` and `USD/EUR ask = 1 / EUR/USD bid`.
- **`1/x` is not exact.** `1/1.0852 = 0.92148912642830814...` never terminates, so a derived rate must be rounded to a `MathContext` (16 significant digits in [`FxRate`](snippets/src/main/java/com/acme/invest/fx/FxRate.java)). Consequences: `inverse().inverse()` can differ from the original in the last digits, and **mid of the inverse ≠ inverse of the mid** (0.9216590174914402 vs 0.9216589861751152 in [`CurrencyConverterTest`](snippets/src/test/java/com/acme/invest/fx/CurrencyConverterTest.java)). This is why you **persist the rate actually applied** and never recompute it later.
- **Provenance**: `source` (liquidity provider, fixing name) and `asOf` (when it was observed). Add `derived = true` for inverse and cross rates.

### 3.2 Snapshots for auditability

`pricing-service` publishes immutable, identified **FX snapshots** (on `prices.v1`; storage is append-only). A conversion records the `snapshotId`, `appliedRate`, `midRate`, `rateAsOf` and the rounding mode. Months later, "why did I get 920.10 EUR?" can be answered by reading one row and replaying it.

```mermaid
sequenceDiagram
    participant LP as Liquidity provider
    participant PS as pricing-service
    participant K as Kafka prices.v1
    participant OS as order-service
    participant PF as portfolio-service
    LP->>PS: streaming quotes EUR/USD bid/ask
    PS->>PS: validate (not crossed, not stale, within band)
    PS->>K: FxSnapshot{snapshotId, asOf, rates}
    K->>OS: consume, keep latest + store history
    Note over OS: Customer buys USD stock from EUR wallet
    OS->>OS: rateFor(EUR/USD, now, maxAge) - reject stale
    OS->>OS: Conversion{source, target, appliedRate, mid, fee, snapshotId}
    OS->>PF: executions.v1 TradeExecuted{fxConversionId, fxSnapshotId}
    PF->>PF: book EUR debit + USD credit + fee, linked to conversion
```

Also define what happens when rates are **stale or missing**. Conversion fails closed (`FX_RATE_UNAVAILABLE`, HTTP 503) rather than using yesterday's rate. Valuation screens may show the last rate with an "as of" timestamp.

### 3.3 Conversion with explicit rounding

[`CurrencyConverter`](snippets/src/main/java/com/acme/invest/fx/CurrencyConverter.java) has two entry points because they follow different rules:

| | `convertForCustomer` (real FX trade) | `convertForReporting` (valuation) |
|---|---|---|
| Rate | Customer side of the quote (bid when selling base) **minus markup** | Mid |
| Rounding | Policy per country (`DOWN` in the example: never pay out a fraction we did not receive) | `HALF_EVEN` |
| Fee | `fee = atMid − converted`, disclosed | Zero |
| Booked? | Yes: ledger entries + `fx_conversion` row | No, indicative only |

Worked example (from the tests): snapshot `EUR/USD 1.0848 / 1.0852`, markup 15 bps, customer converts **EUR 1,000.00 to USD**:

```text
applied = 1.0848 x (1 - 0.0015)  = 1.0831728
target  = 1000.00 x 1.0831728    = 1083.1728  -> DOWN -> USD 1083.17
at mid  = 1000.00 x 1.0850       = USD 1085.00
fee     = 1085.00 - 1083.17      = USD 1.83   (spread + markup + rounding)
```

Rules: multiply at full precision, **round once**, at the end, to the **target** currency's minor units. Rounding intermediate legs adds error and makes the result depend on the order of operations.

### 3.4 Cross rates via a pivot

There is often no direct EUR/JPY quote from your provider. Go through a pivot (USD): `EUR/JPY = EUR/USD × USD/JPY`, bid × bid and ask × ask. The cross spread is wider than either leg, which is the real cost of having no direct market. The cross is only as fresh as its **stalest leg**. Example from the tests: `1.0848 × 148.20 = 160.76736`, so EUR 1,000.00 becomes **JPY 160,767** (0 decimals). [`FxSnapshot.rateFor`](snippets/src/main/java/com/acme/invest/fx/FxSnapshot.java) resolves direct → inverse → cross via pivot.

### 3.5 FX fees and spread

The FX margin is revenue and a cost to the customer, so it must be **transparent**: EU/UK investment firms owe clients costs and charges disclosure under MiFID II, and FX conversion costs on a trade are part of the cost picture. Keep `midRate`, `appliedRate` and `fee` on every conversion so ex-ante quotes ("you will pay about...") and ex-post annual cost reports can be generated from data, not re-derived. The markup is per-country configuration (`fx-markup-bps` in [`markets.yaml`](snippets/src/main/resources/markets.yaml)) because pricing differs by market.

### 3.6 When to convert: trade time vs display time

- **Convert at trade time** when money actually moves: buying a USD stock from a EUR wallet (auto-FX), withdrawing in another currency, or paying a dividend in USD into a EUR-only account. The conversion is booked, its rate is final, and it produces a realised result.
- **Convert at display time** for valuation: "your portfolio is worth EUR X" uses the current snapshot mid and is never stored as a balance.
- **Never store converted balances as truth.** Positions and cash are held in their own currencies (one wallet per currency: `PRIMARY KEY (account_id, currency)`). Reporting-currency figures are a view.
- Product choice: **multi-currency wallets** (customer holds USD and decides when to convert, fewer conversions) vs **auto-FX on every trade** (simpler UX, more conversions and fees, and every sell creates a realised FX result).

### 3.7 Portfolio valuation in a reporting currency

[`PortfolioValuation`](snippets/src/main/java/com/acme/invest/portfolio/PortfolioValuation.java) follows a documented policy:

1. Value each position in its own currency: `qty × price` rounded HALF_EVEN to the currency's minor units.
2. Group securities and cash **by currency** and sum exactly (`Collectors.groupingBy(Money::currency, TreeMap::new, reducing(...))`).
3. Convert each **currency subtotal once** at the snapshot mid, then sum.

Converting per subtotal instead of per position means fewer rounding steps, and the total equals the sum of the lines the user sees. Test example: EUR 1,503.25 + USD 2,000.00 + JPY 285,050 → **EUR 5,119.06** with snapshot `fx-snap-9001` recorded on the result.

### 3.8 Realised vs unrealised FX P&L

A EUR investor holding a USD stock has two sources of P&L. With `fx` = EUR per USD:

```text
total = q·p1·fx1 − q·p0·fx0
price effect = q·(p1 − p0)·fx1        (price move, at today's rate)
FX effect    = q·p0·(fx1 − fx0)       (rate move on the original cost)
price + FX = total   (exactly, before rounding)
```

- **Unrealised**: the position is open. Uses current price and current rate, and moves every tick.
- **Realised**: on a sale (or an actual currency conversion of cash). Uses the **booked** sale price and rate and the **booked** purchase cost and rate (from the stored `Conversion`s). Once realised, it never changes.
- Example from the tests: the stock is up 5% in USD but the USD fell 10% against EUR, so price +42.75, FX −95.00, total **−52.25 EUR**. Customers do ask why they lost money on a stock that went up. The breakdown answers that question.
- The cost basis rules for tax (FIFO, average cost, per-country pooling rules) are country-specific, which is another reason for the market strategy in section 6.

### 3.9 Rounding policy is a documented business rule

Write it down, get it signed off (finance, compliance), put it in config, and test it:

| Operation | Mode | Reason |
|---|---|---|
| Customer FX conversion payout | `DOWN` (or per contract) | Never pay out value we did not receive. Must match the disclosed terms |
| Fees charged | `HALF_EVEN` or `UP` (per fee schedule) | Must match the published tariff exactly |
| Valuation / reporting | `HALF_EVEN` | Unbiased over many lines |
| Allocation | Largest remainder | Sum must equal the total |
| Tax withholding | As the tax authority specifies | Not your choice |

---

## 4. Time: instants, local dates, calendars, settlement

### 4.1 Which type for what

| Type | Meaning | Use for | Storage |
|---|---|---|---|
| `Instant` | A point on the UTC timeline | Event times: `createdAt`, `executedAt`, rate `asOf` | `TIMESTAMPTZ` / ISO-8601 `...Z` / Avro `timestamp-micros` |
| `LocalDate` | A calendar date with no zone | Trade date, settlement date, birth date, tax year start, holiday | `DATE` / Avro `date` |
| `ZonedDateTime` | Local date-time + region (`Europe/Madrid`) with DST rules | Computing "09:30 New York on 9 March" → Instant, scheduling | Usually not stored. Store Instant + zone id if needed |
| `OffsetDateTime` | Date-time + fixed offset (`+01:00`) | API payloads (unambiguous), JDBC mapping | `TIMESTAMPTZ` |
| `LocalDateTime` | Wall-clock time with no zone | Almost never in a backend. It is ambiguous | Avoid |
| `LocalTime` | Time of day | Session open/close in a venue's zone | Config |

**Store UTC, display in the user's zone.** The question that matters in an interview is *which* zone for *which* concept:

- **Venue zone**: trade date, session open/close (`ExchangeCalendar.tradeDate`).
- **Currency / CSD calendar**: settlement business days.
- **Booking country's statement zone**: "end of day", monthly statements, tax year (`markets.yaml statement-zone`).
- **Device zone**: what the user sees right now.

Inject a `Clock` everywhere (`CurrencyConverter(Clock)`), so tests can pin "now" and simulate DST days.

### 4.2 Market calendars and trading sessions

Each venue (identified by its ISO 10383 MIC: `XNYS`, `XETR`) has a zone, session hours, half days and holidays. In [`ExchangeCalendar`](snippets/src/main/java/com/acme/invest/calendar/ExchangeCalendar.java), session times are local `LocalTime`s and are converted to an `Instant` **per date**, which handles DST without special cases. Holidays are **data** loaded from a maintained source and refreshed yearly. Add an alert for "no holidays loaded for next year".

**DST mismatch**: the US and Europe change clocks on different dates. Real JDK 21 output:

```text
2026-03-06 NYSE opens at 15:30 Madrid time
2026-03-09 NYSE opens at 14:30 Madrid time     <- US already on DST, Europe not yet
2026-03-30 NYSE opens at 15:30 Madrid time
```

A job scheduled as "15:30 CET, US open" is wrong for those weeks. Schedule in the venue's zone instead.

### 4.3 Settlement dates and business-day calculation

[`SettlementDateCalculator`](snippets/src/main/java/com/acme/invest/calendar/SettlementDateCalculator.java):

- **Trade date = venue-local date of the execution.** An extended-hours fill at 22:30 New York on Thursday is 03:30 UTC on Friday. The trade date is Thursday, so T+1 is Friday. Using the UTC date would give Monday.
- **Count N business days on the joint calendar** of the venue/CSD **and** the settlement currency's payment system. NYSE trades on Columbus Day while the USD payment system is closed, so T+1 from Friday 9 Oct 2026 is Tuesday 13 Oct.
- The cycle N is **configuration**: the US moved equities to T+1 on 28 May 2024, and the EU's move to T+1 is set for **11 October 2027** (ESMA). The UK and Switzerland announced alignment with that date (check the current status). XETRA example: a trade on Thu 2 Apr 2026 at T+2 skips Good Friday, the weekend and Easter Monday, and settles **Wed 8 Apr 2026**.

### 4.4 DST traps

Real JDK 21 output for `Europe/Madrid`:

```text
2026-03-29 : 23 hours
2026-10-25 : 25 hours
02:30 on 2026-03-29 in Madrid does not exist; ZonedDateTime.of shifts it to: 2026-03-29T03:30+02:00[Europe/Madrid]
```

- "Daily" ≠ "every 24h". Use `plusDays(1)` on a `ZonedDateTime`/`LocalDate`, not `plus(Duration.ofHours(24))`.
- A cron job at 02:30 local time either never runs or runs twice. Schedule batch jobs in UTC, or at local times outside the 01:00-03:00 window.
- Use `date.atStartOfDay(zone)`, not `atTime(00:00)`: some zones skip midnight on DST days.
- Time-zone rules change (governments change DST policy). Keep the JDK's tzdata updated, and store instants and zone IDs, not offsets, for future local times.

### 4.5 Statements and "end of day" per country

"Transactions in March" for a Spanish account means `[2026-03-01T00:00 Europe/Madrid, 2026-04-01T00:00 Europe/Madrid)`, which is `[2026-02-28T23:00Z, 2026-03-31T22:00Z)` because the offset changes mid-month. [`StatementPeriods`](snippets/src/main/java/com/acme/invest/calendar/StatementPeriods.java) builds **half-open** instant ranges, so nothing is counted twice or lost at the boundary. A trade at 22:30Z on 31 March is on April's statement. Likewise, end-of-day positions for regulatory or tax reports are taken at a defined local cut-off per country, and the UK tax year starts on 6 April **UK time**.

---

## 5. i18n and l10n

**i18n** (internationalization) means engineering the product so it *can* be localized: no hard-coded text, formats or currency assumptions. **l10n** (localization) is producing the actual translations and locale-specific formats.

### 5.1 Formatting: the real outputs

The JDK uses Unicode **CLDR** locale data by default since JDK 9. Output from [`LocaleFormattingDemo`](snippets/src/main/java/com/acme/invest/i18n/LocaleFormattingDemo.java) on **JDK 21.0.13**, with invisible characters made visible (`[NBSP]` = U+00A0 no-break space, `[NNBSP]` = U+202F narrow no-break space, `[RLM]`/`[LRM]`/`[ALM]` = bidi marks):

Money (`EUR 1234567.89`, `JPY 1234567`, `KWD 1234.567`, `USD -1234.50`):

```text
en-US            | €1,234,567.89          | ¥1,234,567         | KWD1,234.567     | -$1,234.50
en-GB            | €1,234,567.89          | JP¥1,234,567       | KWD1,234.567     | -US$1,234.50
de-DE            | 1.234.567,89[NBSP]€    | 1.234.567[NBSP]¥   | 1.234,567[NBSP]KWD | -1.234,50[NBSP]$
de-CH            | EUR[NBSP]1’234’567.89  | ¥[NBSP]1’234’567   | KWD[NBSP]1’234.567 | $-1’234.50
fr-FR            | 1[NNBSP]234[NNBSP]567,89[NBSP]€ | 1[NNBSP]234[NNBSP]567[NBSP]JPY | 1[NNBSP]234,567[NBSP]KWD | -1[NNBSP]234,50[NBSP]$US
es-ES            | 1.234.567,89[NBSP]€    | 1.234.567[NBSP]JPY | 1.234,567[NBSP]KWD | -1.234,50[NBSP]US$
nl-NL            | €[NBSP]1.234.567,89    | JP¥[NBSP]1.234.567 | KWD[NBSP]1.234,567 | US$[NBSP]-1.234,50
ja-JP            | €1,234,567.89          | ￥1,234,567         | KWD1,234.567     | -$1,234.50
hi-IN            | €1,234,567.89          | JP¥1,234,567       | KWD1,234.567     | -$1,234.50
ar-EG            | [RLM]١٬٢٣٤٬٥٦٧٫٨٩[NBSP]€ | [RLM]١٬٢٣٤٬٥٦٧[NBSP]JP¥ | [RLM]١٬٢٣٤٫٥٦٧[NBSP]د.ك.[RLM] | [ALM]-[RLM]١٬٢٣٤٫٥٠[NBSP]US$
ar-EG-u-nu-latn  | [RLM]1,234,567.89[NBSP]€ | [RLM]1,234,567[NBSP]JP¥ | [RLM]1,234.567[NBSP]د.ك.[RLM] | [RLM][LRM]-1,234.50[NBSP]US$
```

Numbers, percent, compact (`1234567.891`, `0.0725`, `2500000`):

```text
en-US            | 1,234,567.891    | 7.25%      | 2.5M
de-DE            | 1.234.567,891    | 7,25[NBSP]% | 2,5[NBSP]Mio.
de-CH            | 1’234’567.891    | 7.25%      | 2.5[NBSP]Mio.
fr-FR            | 1[NNBSP]234[NNBSP]567,891 | 7,25[NBSP]% | 2,5[NBSP]M
nl-NL            | 1.234.567,891    | 7,25%      | 2,5[NBSP]mln.
ja-JP            | 1,234,567.891    | 7.25%      | 250万
hi-IN            | 1,234,567.891    | 7.25%      | 25[NBSP]लाख
ar-EG            | ١٬٢٣٤٬٥٦٧٫٨٩١    | ٧٫٢٥٪[ALM] | ٢٫٥[NBSP]مليون
```

Dates (one Instant `2026-03-09T14:30Z`, shown in each user's zone; `MEDIUM,SHORT` and `FULL`):

```text
en-US  America/New_York  | Mar 9, 2026, 10:30[NNBSP]AM    | Monday, March 9, 2026
en-GB  Europe/London     | 9 Mar 2026, 14:30              | Monday, 9 March 2026
de-DE  Europe/Berlin     | 09.03.2026, 15:30              | Montag, 9. März 2026
es-ES  Europe/Berlin     | 9 mar 2026, 15:30              | lunes, 9 de marzo de 2026
ja-JP  Asia/Tokyo        | 2026/03/09 23:30               | 2026年3月9日月曜日
```

What to take from this:

- **Locale and currency are independent**: `de-DE` formats USD as `-1.234,50 $`, and `en-GB` disambiguates `US$`. The locale gives separators and symbol position. The currency gives the symbol and the decimals.
- **Separators are not plain spaces**: NBSP in German/Spanish, NNBSP in French grouping, and NNBSP before `AM` in `en-US` times (since JDK 20 / CLDR 42). Tests and string-parsing code that assume `' '` break, and so do some PDF fonts.
- `de-CH` groups with `’`, `ja-JP` uses the full-width `￥`, and Arabic uses Arabic-Indic digits unless you add the Unicode extension `-u-nu-latn`.
- **The JDK's `DecimalFormat` does not do Indian lakh/crore grouping** (`12,34,567.89`): `hi-IN` prints `1,234,567.891`. ICU4J does it correctly. This is a real gap if you serve India.
- `CompactNumberFormat` defaults to 0 fraction digits, so 2,500,000 shows as `2M` unless you set `setMaximumFractionDigits(1)`.
- **Parsing is locale-sensitive too**: `"1.234"` parses to `1.234` in en-US and to `1234` in de-DE. APIs accept only machine format (`"1234.50"`) and never localized input.
- `NumberFormat` and `DecimalFormat` are **not thread-safe**. `DateTimeFormatter` is.
- CLDR data changes with JDK upgrades, so pin the JDK in CI and expect formatting snapshot tests to need updates ([`MoneyFormatterTest`](snippets/src/test/java/com/acme/invest/i18n/MoneyFormatterTest.java) uses ` `/` ` escapes explicitly).

**Where to format.** Ideally in the **client** (web `Intl.NumberFormat`, iOS/Android formatters), which knows the device locale. The API returns `{"amount":"1234.50","currency":"USD"}` and ISO-8601 instants. The backend formats only for e-mails, push notifications, PDFs and statements, using [`MoneyFormatter`](snippets/src/main/java/com/acme/invest/i18n/MoneyFormatter.java) and the user's stored locale.

### 5.2 Spring: Accept-Language, MessageSource, resource bundles

- **Locale resolution**: [`I18nConfig`](snippets/src/main/java/com/acme/invest/i18n/I18nConfig.java) uses `AcceptHeaderLocaleResolver` with the **supported** languages and default English. `Accept-Language: fr-CH, fr;q=0.9, en;q=0.8` resolves to `fr` (matched against what we ship). Never fall back to the JVM default locale, which is the container's, not the user's. A logged-in user's saved preference should win (the client sends it, or a custom resolver reads a JWT claim).
- **MessageSource**: Spring Boot auto-configures it from `spring.messages.*` ([`application.yaml`](snippets/src/main/resources/application.yaml)). Bundles live in [`i18n/messages*.properties`](snippets/src/main/resources/i18n/). The fallback chain is `messages_fr_CH` → `messages_fr` → `messages` (with `fallback-to-system-locale: false`).
- **Two traps worth knowing:**
  - MessageFormat syntax treats `'` as a quote character, so French `n'est` must be written `n''est`. Otherwise the text after it, including the `{0}`, silently disappears.
  - With the default `always-use-message-format: false`, messages **without arguments** skip MessageFormat. The same `''` then appears doubled in the output. Set it to `true` so every message is parsed the same way.
- **CI guard**: [`MessageBundlesTest`](snippets/src/test/java/com/acme/invest/i18n/MessageBundlesTest.java), parameterised per language, checks that every language has the same keys and the same placeholders as the default bundle, valid MessageFormat syntax, a title and detail for every `ApiErrorCode`, and no placeholder swallowed by a lone quote.

### 5.3 Translatable error codes in APIs

**Codes in the API, text in the client.** The stable contract is the `code` (`INSUFFICIENT_FUNDS`) plus structured `args`. The client maps the code to its own translation and formats the args with the device locale. The server still includes a localized `title`/`detail` (RFC 9457 problem details) for clients without translations: back office, partners, logs.

```http
HTTP/1.1 422
Content-Type: application/problem+json

{
  "type": "https://api.acme-invest.example/problems/insufficient-funds",
  "title": "Unzureichendes Guthaben",
  "status": 422,
  "detail": "Für diese Order werden 1.250,00 € benötigt, verfügbar sind 980,10 €.",
  "code": "INSUFFICIENT_FUNDS",
  "args": { "required": {"amount":"1250.00","currency":"EUR"},
            "available": {"amount":"980.10","currency":"EUR"} }
}
```

Implementation: domain code throws [`DomainException(code, args)`](snippets/src/main/java/com/acme/invest/i18n/DomainException.java) **without any text**. [`LocalizedProblemHandler`](snippets/src/main/java/com/acme/invest/i18n/LocalizedProblemHandler.java) (extends `ResponseEntityExceptionHandler`) resolves `error.<CODE>.title/.detail` for `LocaleContextHolder.getLocale()`, pre-formats `Money` and `LocalDate` arguments (MessageFormat knows neither), and adds `code` + raw `args`. Spring MVC's own exceptions are localized through the same MessageSource with Spring's message-code convention `problemDetail.title.<exception FQCN>` / `problemDetail.<exception FQCN>`. Renaming a code is a breaking change. Rewording a message is not.

### 5.4 Pluralisation (ICU MessageFormat)

English has two plural forms. Polish, Russian and Czech have three or four, and Arabic has six (CLDR plural categories `zero/one/two/few/many/other`). The JDK has only `ChoiceFormat`, which maps **numeric ranges**. It works for en/de/es:

```text
You have no open orders.
You have one open order.
You have 2 open orders.
You have 1,500 open orders.
```

It cannot express "2-4 but not 12-14" (Polish *few*). Use **ICU4J**'s `MessageFormat` with CLDR plural rules (not run here, because ICU4J was not available in the build sandbox):

```java
// com.ibm.icu.text.MessageFormat, com.ibm.icu.util.ULocale
var mf = new MessageFormat("{count, plural, one{# zlecenie} few{# zlecenia} many{# zleceń} other{# zlecenia}}",
        new ULocale("pl"));
mf.format(Map.of("count", 1));  // 1 zlecenie
mf.format(Map.of("count", 3));  // 3 zlecenia
mf.format(Map.of("count", 5));  // 5 zleceń
```

Rule of thumb: never build sentences by concatenation (`count + " order" + (count == 1 ? "" : "s")`). Word order and grammar differ by language, so the whole sentence with placeholders is one translatable unit. Mobile and web clients have the same ICU syntax (ICU-based i18n libraries).

### 5.5 Sorting / collation

Real output for `[Zoë, Ångström, apple, Österreich, Zebra, Örebro, Äpfel]`:

```text
String.compareTo : [Zebra, Zoë, apple, Äpfel, Ångström, Örebro, Österreich]
Collator en-GB   : [Ångström, Äpfel, apple, Örebro, Österreich, Zebra, Zoë]
Collator de-DE   : [Ångström, Äpfel, apple, Örebro, Österreich, Zebra, Zoë]
Collator sv-SE   : [apple, Zebra, Zoë, Ångström, Äpfel, Örebro, Österreich]
```

`String.compareTo` sorts by UTF-16 code unit (uppercase first, accented letters last), which is wrong for every language. In Swedish, Å/Ä/Ö are separate letters **after Z**. Use `java.text.Collator` (not thread-safe, so create one per use or pool it) or sort in the client. Database `ORDER BY` depends on the column's collation, so an instrument search sorted in SQL is sorted by the DB's rules, not the user's.

Related: `toUpperCase()`/`toLowerCase()` without a locale use the JVM default. In Turkish, `"TITLE".toLowerCase()` gives a dotless `ı`. Always pass `Locale.ROOT` for machine strings such as codes, enum names and headers (as in `LocalizedProblemHandler`).

### 5.6 Right-to-left, names, addresses, phone numbers

- **RTL** (Arabic, Hebrew): layout mirroring is a client concern, but the backend must not break bidi text. Do not strip the `RLM`/`ALM` marks that formatters insert (see the Arabic output), and never assemble mixed-direction strings by concatenation in PDFs. Use Unicode bidi isolation or a proper template.
- **Names**: do not assume "first + last". Some people have one name, some have several family names (Spain: two surnames), and the order varies. Store what the KYC document says (full legal name, plus given and family name where the document has them) and a separate display name. Allow Unicode, and keep a Latin transliteration only when a downstream system (a payment scheme, a regulator report) requires it.
- **Addresses**: formats vary by country (postcode position, no postcode at all, prefectures, building names). Store structured fields + country (ISO 3166-1 alpha-2), validate per country, and render with per-country templates.
- **Phone numbers**: store in **E.164** (`+34600123456`), parse and validate with Google's libphonenumber, display in national or international format. Never store "local" numbers without a country.

---

## 6. Multi-country architecture

### 6.1 Country as a first-class dimension

- **Data**: every account has a `country` (booking country, KYC-verified) and every row that is country-dependent carries it or can reach it in one join. Country-dependent data includes cash wallets, tax wrapper subscriptions, statements and regulatory reports.
- **Events**: `country` is a field in `TradeExecuted` ([Avro](snippets/src/main/avro/TradeExecuted.avsc)), so consumers (tax reporting, regulatory reporting, notifications) never call back to find it. Partition by `accountId` (ordering per account), not by country, because country partitioning gives hot partitions.
- **Code**: no `if ("GB".equals(country))` scattered through services. Use one lookup: `marketRulesRegistry.forCountry(account.country())`.
- Use **ISO 3166-1 alpha-2** codes (`GB`, not `UK`). The registry test asserts that `"UK"` is rejected.

### 6.2 Per-country configuration + strategy per market

```mermaid
classDiagram
    class MarketRules {
      <<interface>>
      +country() String
      +config() CountryConfig
      +checkOrder(OrderCheck) List~Violation~
      +checkDeposit(DepositCheck) List~Violation~
    }
    class DefaultMarketRules {
      config-driven: products, fractional shares
    }
    class UkMarketRules {
      ISA allowance per tax year
      -SubscriptionLedger ledger
    }
    class MarketRulesRegistry {
      +forCountry(iso2) MarketRules
    }
    class MarketRulesProperties {
      Map~String,CountryConfig~ countries
    }
    MarketRules <|.. DefaultMarketRules
    DefaultMarketRules <|-- UkMarketRules
    MarketRulesRegistry --> MarketRules
    MarketRulesRegistry --> MarketRulesProperties
```

- **Configuration first** ([`markets.yaml`](snippets/src/main/resources/markets.yaml) → [`MarketRulesProperties`](snippets/src/main/java/com/acme/invest/market/MarketRulesProperties.java), a `@ConfigurationProperties` record): products offered, fractional shares on/off, KYC document types (ES: DNI/NIE, DE: national ID card, GB: driving licence), default currency and locale, statement zone, data region, FX markup and tax wrapper limits.
- **Code only for behaviour config cannot express**: [`UkMarketRules`](snippets/src/main/java/com/acme/invest/market/UkMarketRules.java) checks an ISA deposit against the allowance remaining **in the current UK tax year**. The tax year runs 6 April to 5 April, so a deposit on 5 April 2027 counts against 2026/27. The allowance *value* stays in config, the *rule* in code.
- [`MarketRulesRegistry`](snippets/src/main/java/com/acme/invest/market/MarketRulesRegistry.java) gives every configured country `DefaultMarketRules` unless a specialised bean exists, and it **fails at startup** if a strategy has no configuration. The interface is deliberately **not sealed**: adding a market should add a class, not edit the interface.
- **Feature flags vs config**: config describes *what the market is* (regulated facts, changed through a reviewed PR with compliance sign-off). Feature flags control *rollout* (enable the new savings plan for 5% of DE users). Do not use a runtime flag service for regulated facts unless it has audit, approval and history.
- Violations carry codes + args (localized later), and **all** violations are returned, not only the first.

### 6.3 Regulatory and tax differences (headline level)

Know these as headlines. Details belong to compliance.

- **EU: MiFID II / MiFIR** apply to investment firms: client categorisation, appropriateness tests for execution-only complex products, suitability for advice, best execution, **costs and charges disclosure**, transaction reporting, record keeping and product governance.
- **UK**: after Brexit the UK runs an onshored "UK MiFID" regime (in full effect since the end of the transition period, 31 December 2020) under the FCA. It is diverging over time, so treat the UK as a separate regulatory market even where rules look the same.
- **PRIIPs (EU)**: retail investors need a Key Information Document for packaged products. This is the well-known reason EU retail clients usually cannot buy US-domiciled ETFs, which is a perfect example of "product availability is a per-country rule". The UK has its own, diverging regime (check current FCA rules).
- **Tax wrappers** differ completely by country. UK **ISA**: annual subscription allowance of £20,000 per tax year. It is also a good example of why limits belong in configuration: the Autumn Budget 2025 announced a lower cash ISA limit from April 2027, and Budget 2026 reversed that plan. Always check current HMRC rules. Other countries have different wrappers, or none.
- **Transaction taxes** exist in some markets (for example UK stamp duty on UK shares, and the financial transaction taxes of France and Spain on certain domestic shares). They are per-instrument and per-country, so model them as configured fee rules (rate, scope, thresholds) with effective dates, never as constants.
- **KYC/AML**: the accepted identity documents, address proof and screening requirements differ per country.

### 6.4 Data residency and GDPR

- **GDPR** (EU) and **UK GDPR** do not, by themselves, require storing data inside the EU/UK. They **restrict transfers** outside it (adequacy decisions, standard contractual clauses, transfer assessments). In practice, regulators, customers' contracts and risk appetite often push for in-region storage anyway, so design for it.
- Design: a `dataRegion` per country (`markets.yaml`). PII and account data live in that region. Global, non-personal reference data (instruments, FX rates, calendars) can be replicated everywhere. Logs and traces must not carry PII across regions, so log codes and ids and never names, IBANs or document numbers. The right to erasure conflicts with record-keeping obligations (financial records must be kept for years): document the legal basis and use crypto-shredding or pseudonymisation where allowed.

### 6.5 Multi-region deployment implications

```mermaid
flowchart TB
    subgraph Global["Global (replicated, no PII)"]
        REF[Instrument master / calendars]
        FX[pricing-service FX snapshots]
    end
    subgraph EU["Cell eu-central-1 (DE, ES ...)"]
        GW1[API gateway] --> OS1[order-service] --> K1[(Kafka)]
        K1 --> PF1[portfolio-service] --> DB1[(Aurora EU)]
    end
    subgraph UK["Cell eu-west-2 (GB)"]
        GW2[API gateway] --> OS2[order-service] --> K2[(Kafka)]
        K2 --> PF2[portfolio-service] --> DB2[(Aurora UK)]
    end
    R[Edge routing by account's home region] --> GW1
    R --> GW2
    REF -. replicate .-> EU
    REF -. replicate .-> UK
    FX -. replicate .-> EU
    FX -. replicate .-> UK
```

- **Cell per region**: same code, different config, and the account's **home region** decides routing (token claim or a global directory). Avoid synchronous cross-region calls on the order path, because they add latency and a failure domain.
- Kafka topics per cell. Events carry `country`. Cross-region aggregation (group finance, BI) goes through a controlled pipeline with pseudonymised data.
- Batch jobs (statements, end-of-day valuation, regulatory reports) run per country in the country's zone. "Midnight" is several different instants.
- Release management: the same artefact everywhere, with per-country config and flags. Avoid per-country forks of the code.

### 6.6 Testing a matrix of locales, currencies and countries

- **Parameterised JUnit 5 tests** across the matrix: `@CsvSource` for money edge cases (EUR/JPY/KWD/CLF, negatives), `@MethodSource` for locale × currency formatting with exact expected strings, `@ValueSource` per shipped language for bundle completeness, and per-country product rules. See the tests under [`snippets/src/test`](snippets/src/test/java/com/acme/invest).
- **Do not test the full cross product.** Pick representative values per dimension: 0/2/3-decimal currencies, a comma-decimal locale, an RTL locale, a non-Latin-digit locale, a market with a different settlement calendar, and a DST transition date. Combine them pairwise.
- **Run CI with a hostile JVM default**: `-Duser.timezone=Pacific/Kiritimati -Duser.language=tr -Duser.country=TR`. Any code that silently relies on the default zone or locale (`LocalDate.now()`, `toLowerCase()`, `String.format("%.2f")`) then fails visibly.
- Fixed `Clock`s for DST days, month ends, tax-year boundaries (5/6 April) and holidays (Good Friday, Columbus Day).

---

## 7. Snippet index

All under [`snippets/src`](snippets/src). Standalone domain classes and all tests were compiled and run on **JDK 21.0.13** (85 test invocations passing).

| File | What it shows |
|---|---|
| [`money/Money.java`](snippets/src/main/java/com/acme/invest/money/Money.java) | Value object: normalised scale, explicit rounding, minor units, allocation, comparison |
| [`fx/CurrencyPair.java`](snippets/src/main/java/com/acme/invest/fx/CurrencyPair.java), [`fx/FxRate.java`](snippets/src/main/java/com/acme/invest/fx/FxRate.java) | Base/quote, bid/ask/mid, inverse with swapped sides, cross |
| [`fx/FxSnapshot.java`](snippets/src/main/java/com/acme/invest/fx/FxSnapshot.java) | Identified rate set: direct → inverse → pivot resolution, staleness |
| [`fx/CurrencyConverter.java`](snippets/src/main/java/com/acme/invest/fx/CurrencyConverter.java) | Customer vs reporting conversion, markup, fee, audit record |
| [`portfolio/PortfolioValuation.java`](snippets/src/main/java/com/acme/invest/portfolio/PortfolioValuation.java) | Stream grouping by currency, convert per bucket, FX P&L split |
| [`calendar/*`](snippets/src/main/java/com/acme/invest/calendar) | Holiday calendars (joint), exchange sessions, settlement date, statement periods |
| [`i18n/MoneyFormatter.java`](snippets/src/main/java/com/acme/invest/i18n/MoneyFormatter.java), [`i18n/LocaleFormattingDemo.java`](snippets/src/main/java/com/acme/invest/i18n/LocaleFormattingDemo.java) | Locale-aware formatting, collation, plurals, DST (outputs above) |
| [`i18n/I18nConfig.java`](snippets/src/main/java/com/acme/invest/i18n/I18nConfig.java), [`ApiErrorCode`](snippets/src/main/java/com/acme/invest/i18n/ApiErrorCode.java), [`DomainException`](snippets/src/main/java/com/acme/invest/i18n/DomainException.java), [`LocalizedProblemHandler`](snippets/src/main/java/com/acme/invest/i18n/LocalizedProblemHandler.java) | Spring locale resolution and localized ProblemDetail |
| [`resources/i18n/messages*.properties`](snippets/src/main/resources/i18n) | en (default), de, es, fr bundles |
| [`persistence/*`](snippets/src/main/java/com/acme/invest/persistence), [`json/MoneyJsonComponent.java`](snippets/src/main/java/com/acme/invest/json/MoneyJsonComponent.java) | JPA embeddable + converter, Jackson (de)serializer |
| [`market/*`](snippets/src/main/java/com/acme/invest/market), [`resources/markets.yaml`](snippets/src/main/resources/markets.yaml) | Per-country config, strategy per market, registry |
| [`db/migration/V10__multicurrency_money.sql`](snippets/src/main/resources/db/migration/V10__multicurrency_money.sql), [`dynamodb/cash-balance-item.json`](snippets/src/main/resources/dynamodb/cash-balance-item.json), [`avro/TradeExecuted.avsc`](snippets/src/main/avro/TradeExecuted.avsc), [`proto/money.proto`](snippets/src/main/proto/money.proto) | Storage and wire formats |
| [`test/.../MoneyTest`](snippets/src/test/java/com/acme/invest/money/MoneyTest.java), [`CurrencyConverterTest`](snippets/src/test/java/com/acme/invest/fx/CurrencyConverterTest.java), [`PortfolioValuationTest`](snippets/src/test/java/com/acme/invest/portfolio/PortfolioValuationTest.java), [`SettlementDateCalculatorTest`](snippets/src/test/java/com/acme/invest/calendar/SettlementDateCalculatorTest.java), [`MoneyFormatterTest`](snippets/src/test/java/com/acme/invest/i18n/MoneyFormatterTest.java), [`MessageBundlesTest`](snippets/src/test/java/com/acme/invest/i18n/MessageBundlesTest.java), [`MarketRulesTest`](snippets/src/test/java/com/acme/invest/market/MarketRulesTest.java) | Parameterised JUnit 5 tests across currencies, locales, languages, countries |

Run the demo yourself:

```bash
cd snippets
javac -d /tmp/out $(find src/main/java -name '*.java' \( -path '*money*' -o -path '*fx*' -o -path '*portfolio*' -o -path '*calendar*' -o -name 'MoneyFormatter.java' -o -name 'LocaleFormattingDemo.java' \))
java -Dstdout.encoding=UTF-8 -cp /tmp/out com.acme.invest.i18n.LocaleFormattingDemo
```

The Spring, JPA and Jackson classes need `spring-boot-starter-web`, `spring-boot-starter-data-jpa` and Jackson on the classpath (Spring Boot 3.x).

---

## 8. Common mistakes / red flags

- `double`/`float` for money anywhere: entity, DTO, JSON number parsed as double, or a JavaScript client doing arithmetic.
- `new BigDecimal(0.1)`, using `equals` for numeric comparison, `divide` without a rounding mode, `stripTrailingZeros().toString()` → `1E+2`.
- Hard-coding 2 decimals (JPY and KWD break), or deriving currency from locale (`NumberFormat.getCurrencyInstance(locale)` without `setCurrency`).
- Rounding intermediate results, rounding in several places with different modes, or no written rounding policy.
- Amount without currency in a table, event or API ("the currency is implied").
- Converting balances and storing the converted value as the truth. Using a rate without a source, timestamp or snapshot id, or recomputing a past conversion with today's rate.
- Using `1/x` of the mid as if it were the inverse quote, or using mid for real customer conversions.
- `LocalDateTime` for event times, `LocalDate.now()` with the JVM default zone, the trade date taken from the UTC date, "24 hours" instead of "1 day".
- One global holiday list for every market, or settlement computed without the currency calendar.
- English text in exceptions sent to clients, concatenated sentences, `count == 1 ? "" : "s"` pluralisation.
- Formatting numbers on the server for API responses. Parsing localized number input in the API.
- `toLowerCase()` without `Locale.ROOT` on codes. Sorting user-visible names with `String.compareTo`.
- `if (country.equals("UK"))` spread through the code (and `UK` is not even the ISO code).
- Tax limits or settlement cycles as Java constants.
- PII crossing regions in logs, traces or analytics. Assuming GDPR simply means "store in the EU".

---

## 9. Interview questions

1. **Why not `double` for money?**
   Binary floating point cannot represent most decimal fractions (0.1 + 0.2 = 0.30000000000000004), the errors accumulate, and reconciliation must be exact. `BigDecimal` is exact decimal arithmetic with explicit rounding. Also, JSON numbers become doubles in JavaScript, so amounts travel as strings.

2. **`BigDecimal("2.0").equals(new BigDecimal("2.00"))`?**
   `false`, because `equals` compares the scale as well. `compareTo` returns 0. So `HashSet` and `HashMap` treat them as different keys while `TreeSet` treats them as the same. My `Money` normalises the scale to the currency's minor units in the constructor, so record equality is numeric equality.

3. **How do you handle JPY and KWD?**
   Minor units come from ISO 4217 (`Currency.getDefaultFractionDigits()`): JPY 0, KWD 3. `Money` validates and normalises to that scale, formatters set fraction digits from the currency, DB columns use a scale large enough for all currencies (NUMERIC(19,4)), and tests cover 0-, 2-, 3- and 4-decimal currencies.

4. **Split EUR 100 among three accounts.**
   Largest remainder: work in minor units, floor each share, give the leftover cents to the largest remainders (ties by index for determinism). The result is 33.34 / 33.33 / 33.33, and the parts always sum to the total. Negative amounts are mirrored.

5. **Which rounding mode do you use?**
   It depends on the operation, and it is a documented business rule: HALF_EVEN for valuation (no bias), DOWN for customer payouts from conversions (never pay value we did not receive), and whatever the fee schedule or tax authority says for fees and tax. Round once, at the end, to the target currency's minor units.

6. **Customer converts EUR 1,000 to USD. Walk me through it.**
   Look up EUR/USD in the current snapshot and reject it if stale. The customer sells base, so use the bid and apply our markup. Multiply at full precision and round once. Compute the fee against mid for disclosure. Persist a conversion record (source, target, applied rate, mid, fee, snapshot id, rate timestamp, rounding mode), book the ledger entries, and link the trade event to the conversion id.

7. **Why is the inverse of EUR/USD not simply 1/rate?**
   The sides swap (inverse bid = 1/ask, inverse ask = 1/bid), and 1/x usually does not terminate, so it is rounded to a chosen precision. Mid of the inverse differs from the inverse of the mid, so you store the rate actually applied and never recompute it.

8. **No EUR/JPY quote. What now?**
   Cross via a pivot: EUR/USD × USD/JPY, bid with bid and ask with ask. The spread is wider, and freshness is that of the stalest leg. Mark the rate as derived and record both legs' source.

9. **When do you convert currencies: at trade time or at display time?**
   At trade time when money moves (it is booked, final and realised). At display time for valuation (mid, indicative, never stored as a balance). Balances are kept per currency, and the reporting currency is a view.

10. **Explain realised vs unrealised FX P&L.**
    Unrealised is on open positions at current price and rate, and it changes every tick. Realised is fixed at sale or conversion using booked rates. Total P&L in the base currency splits into a price effect q(p1−p0)fx1 and an FX effect q·p0(fx1−fx0), which explains "the stock went up but I lost money".

11. **How do you store time?**
    Instants in UTC (`TIMESTAMPTZ`, ISO-8601 with `Z`). Business dates are `LocalDate`s in a defined zone: trade date in the venue zone, settlement on the joint venue/currency calendar, statements and tax year in the booking country's zone. Display in the device zone. Inject a `Clock`.

12. **How do you compute a settlement date?**
    Trade date = the venue-local date of the execution. Add N business days on the intersection of the venue/CSD calendar and the settlement currency's payment calendar. N is configuration (US T+1 since May 2024, EU T+1 planned for 11 October 2027). Holidays are maintained data with alerts for missing years.

13. **Give me a DST bug.**
    The US and EU switch DST on different dates, so for about three weeks the NYSE opens at 14:30 instead of 15:30 Madrid time, and a job scheduled at a fixed CET time misses the open. Also: 23/25-hour days break "every 24 hours" logic, and 02:30 local time does not exist on the spring-forward day.

14. **Locale vs currency vs country: why keep them apart?**
    They vary independently: a German-speaking customer resident in Spain, holding USD, using an English UI. Locale drives formatting, language drives translations, country of residence drives regulation and products, and currency drives amounts. Deriving one from another produces wrong products or wrong numbers.

15. **How do you localize API errors?**
    Stable error codes plus structured args are the contract. Clients translate. The server adds an RFC 9457 ProblemDetail with title/detail from MessageSource for the `Accept-Language` locale (falling back to English, never to the JVM default), and Spring MVC's own exceptions are localized through `problemDetail.*` message codes. CI checks that bundles have the same keys and placeholders in every language.

16. **Why is pluralisation hard and what do you use?**
    Languages have different plural categories (Polish one/few/many, Arabic six). `ChoiceFormat` only does numeric ranges. Use ICU MessageFormat with CLDR plural rules, and never concatenate sentence fragments.

17. **How would you design rules for a new country?**
    Add configuration first: products, KYC documents, currency, locale, statement zone, data region, fees, tax wrapper limits. Use the default strategy if behaviour is the same. Write a dedicated `MarketRules` implementation only for behaviour config cannot express (like ISA allowance tracking per tax year). The registry fails startup on inconsistencies. Tests run per country.

18. **What does data residency change in the architecture?**
    A home region per account, a cell deployment per region, PII kept in-region, global non-PII reference data (instruments, FX, calendars) replicated, no synchronous cross-region calls on the hot path, PII-free logs, and per-country batch schedules. GDPR restricts transfers rather than mandating location, but contracts and regulators often require in-region storage anyway.

---

## 10. Explain it in 60 seconds

> "For a multi-country broker I treat money, FX, time and locale as separate, explicit dimensions.
> Money is a `BigDecimal` plus an ISO currency in an immutable value object. It normalises the scale to the currency's minor units, so JPY has zero decimals and KWD three. It never rounds unless you name a rounding mode, and it refuses to add euros to dollars. Allocations use the largest remainder method so no cent is lost.
> FX rates are bid/ask quotes with a source and timestamp, grouped in immutable snapshots. A customer conversion uses their side of the quote plus our markup, rounds once, records the fee for disclosure, and stores the snapshot id so it can be replayed. Valuation uses mid, per currency bucket, and never becomes a stored balance.
> Time is stored as UTC instants. Trade dates, settlement dates, statements and tax years are local dates in a specific zone, computed on joint holiday calendars with the settlement cycle as config.
> APIs return codes and machine values, and clients or MessageSource localize them with CLDR rules.
> Country is first-class: per-country config plus a strategy per market for products, tax wrappers, KYC and data region. A test matrix of currencies, locales and countries keeps all of it honest."
