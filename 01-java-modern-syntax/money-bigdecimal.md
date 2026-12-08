# Money with BigDecimal

> Snippet with printed output for every rule: [BigDecimalDemo.java](snippets/src/main/java/com/acme/invest/syntax/money/BigDecimalDemo.java).
> Money type with scale normalisation: [RecordsDemo.java](snippets/src/main/java/com/acme/invest/syntax/lang/RecordsDemo.java).

## The model

`BigDecimal` = `unscaledValue` (a `BigInteger`) × 10^-`scale`. `1.50` is (150, scale 2); `1.5` is (15, scale 1).
Same value, different representation, and that difference is the root of most bugs below.

`Money(BigDecimal amount, Currency currency)` in Acme Invest: amounts are always paired with an ISO 4217
currency, normalised to the currency's minor units (`EUR` 2, `JPY` 0, `BHD` 3 via `Currency.getDefaultFractionDigits()`),
and arithmetic across currencies is refused unless an explicit FX conversion is applied.

## Rules

| # | Rule | Wrong | Right |
|---|---|---|---|
| 1 | Never `double` for money | `0.1 + 0.2` → `0.30000000000000004` | `new BigDecimal("0.1").add(new BigDecimal("0.2"))` → `0.3` |
| 2 | Never the `double` constructor | `new BigDecimal(0.1)` → `0.1000000000000000055511151231257827021181583404541015625` | `new BigDecimal("0.1")`, or `BigDecimal.valueOf(0.1)` if you truly start from a double |
| 3 | Compare with `compareTo` | `new BigDecimal("2.0").equals(new BigDecimal("2.00"))` → `false` | `a.compareTo(b) == 0`, `x.signum() > 0` |
| 4 | Know which collections use what | `HashSet{2.0, 2.00}` has 2 elements | `TreeSet` has 1; or normalise scale before using as key |
| 5 | `divide` needs scale + rounding | `100 / 3` → `ArithmeticException: Non-terminating decimal expansion` | `divide(three, 2, RoundingMode.HALF_EVEN)` or a `MathContext` |
| 6 | `setScale` needs a rounding mode when it would lose digits | `new BigDecimal("10.005").setScale(2)` → `ArithmeticException: Rounding necessary` | `setScale(2, RoundingMode.HALF_UP)` |
| 7 | It is immutable | `total.add(x);` (result discarded) | `total = total.add(x);` |
| 8 | Round once, at the end, at a defined scale | rounding each line item, then summing | sum at full precision, round the total; or define per-line rounding explicitly in the spec |
| 9 | Print with `toPlainString()` | `new BigDecimal("0.0000001")` prints `1E-7` | `toPlainString()` → `0.0000001` |
| 10 | `stripTrailingZeros()` can produce exponents | `100.00` → `1E+2` | follow with `toPlainString()`, or use `setScale` instead |
| 11 | Scale is currency-dependent | hardcoding `setScale(2)` for JPY | `setScale(currency.getDefaultFractionDigits(), mode)` |
| 12 | Allocation must preserve the total | `100.00 / 3` → three times `33.33` = `99.99` | distribute the remainder unit by unit → `33.34, 33.33, 33.33` |

## Result scale of operations

| Operation | Result scale |
|---|---|
| `add` / `subtract` | max(scale a, scale b) |
| `multiply` | scale a + scale b (`187.45 × 3 × 0.9213` has scale 6) |
| `divide(b)` | exact or exception |
| `divide(b, scale, mode)` | `scale` |
| `divide(b, MathContext.DECIMAL64)` | 16 significant digits |

## Rounding modes (output of the demo)

| Value | HALF_UP | HALF_EVEN | HALF_DOWN | UP | DOWN | CEILING | FLOOR |
|---|---|---|---|---|---|---|---|
| 2.345 | 2.35 | 2.34 | 2.34 | 2.35 | 2.34 | 2.35 | 2.34 |
| 2.355 | 2.36 | 2.36 | 2.35 | 2.36 | 2.35 | 2.36 | 2.35 |
| -2.345 | -2.35 | -2.34 | -2.34 | -2.35 | -2.34 | -2.34 | -2.35 |

- `HALF_EVEN` (banker's rounding): ties go to the even neighbour; no systematic upward bias over many operations. Typical for internal accounting and FX.
- `HALF_UP`: the school rule; often what contracts, regulators or customer statements specify.
- `UP`/`DOWN` are away from / towards zero; `CEILING`/`FLOOR` towards +∞ / −∞ (they differ for negatives).
- Fees: which direction is rounded must be a documented business rule, not a default someone typed.

## Where BigDecimal touches the rest of the stack

- **JSON**: send amounts as strings (`"187.50"`) or make sure the deserialiser reads decimals as `BigDecimal` (Jackson `DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS`); a `double` in the middle silently corrupts values.
- **Database**: `NUMERIC(19, 4)`/`DECIMAL` columns map to `BigDecimal`; never `FLOAT`/`DOUBLE PRECISION`.
- **Kafka events** (`executions.v1`): amount as string + currency code; consumers parse with `new BigDecimal(String)`.
- **Alternatives**: `long` minor units (cents) is fast and exact for a single currency with fixed scale, but breaks on prices with more decimals (FX rates, fractional shares, crypto) and on overflow; use `Math.multiplyExact`. Libraries like JSR 354 (Moneta) exist; most teams wrap `BigDecimal` in their own `Money` record.

## Interview questions

1. **Why not `double` for money?** Binary floating point cannot represent most decimal fractions exactly; errors accumulate and comparisons fail. Money needs exact decimal arithmetic with controlled rounding.
2. **`new BigDecimal(0.1)` vs `BigDecimal.valueOf(0.1)` vs `new BigDecimal("0.1")`?** The first captures the double's exact binary value (a long ugly number). `valueOf` goes through `Double.toString`, giving `0.1`. The String constructor is exact and the right choice for input from text.
3. **Why is `equals` dangerous on BigDecimal?** It compares scale as well as value: `2.0` ≠ `2.00`. Use `compareTo`. Records and `HashMap` keys use `equals`, so normalise scale first.
4. **What happens on `BigDecimal.ONE.divide(new BigDecimal(3))`?** `ArithmeticException`, because the exact result has infinite digits. Give a scale and rounding mode or a `MathContext`.
5. **HALF_UP vs HALF_EVEN?** Same except at exact ties: HALF_UP always rounds ties away from zero, HALF_EVEN to the even digit, which removes the upward bias when rounding many values.
6. **How do you split a 100.00 fee between 3 accounts?** Floor each share at the currency scale (33.33), compute the remainder (0.01) and hand out one minor unit at a time (33.34, 33.33, 33.33). The parts must sum to the original.
7. **How do you compute a VWAP correctly?** Σ(price × qty) at full precision divided by Σqty with an explicit scale and rounding mode, rounding once at the end.
