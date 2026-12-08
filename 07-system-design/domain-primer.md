# Domain primer: from payments to investing

You already know idempotent money movement, authorisation holds, clearing and settlement,
reconciliation and regulators. Investing has the same skeleton with different names and two extra
dimensions: **prices move while you work**, and **you hold assets for clients over time** (custody,
corporate actions). This primer gives you the vocabulary to sound native in a broker design interview.

Regulatory facts below are headline level. Dates and rules marked "verified" were checked against
the regulator's own site in December 2026; everything else: check current rules before relying on it.

---

## 1. Payments concepts you can reuse

| Payments | Investing equivalent | What is different |
|----------|----------------------|-------------------|
| Payment with an idempotency key / end-to-end id | Order with an Idempotency-Key, `clOrdID` in FIX | The "amount" is not fixed for market orders: the fill price is unknown at submission |
| Authorisation hold on a card | Cash reservation for a buy (buying power); position reservation for a sell | Reservation must cover price movement: reserve at limit price, or market price + a buffer |
| Clearing and settlement (SEPA, card schemes) | Clearing via a CCP, settlement at a CSD on T+1/T+2 | Delivery versus payment: securities and cash move together |
| Chargeback / reversal | Trade bust or correction by the venue; failed settlement | Rare, but must be supported in the ledger as compensating entries |
| Reconciliation against bank statements | Reconciliation against executing broker/venue (trades), custodian/CSD (holdings), bank (cash) | Three external truths instead of one |
| ISO 20022 / SWIFT messaging | FIX for orders and executions; ISO 15022/20022 for settlement and corporate actions | FIX is session-based, sequenced, with resend semantics |
| Account balance | Positions (quantity per instrument) + cash per currency + valuation (quantity x price) | Value changes every second without any transaction |
| Safeguarding of client funds | Client asset segregation (cash and securities) | Daily reconciliation obligations, often regulator-mandated |

---

## 2. Order types and time in force

**Order types**
- **Market:** execute now at the best available price. Certainty of execution, not of price. A broker
  reserves cash using the current price plus a buffer, because the fill can be worse.
- **Limit:** buy at or below / sell at or above a price. Certainty of price, not of execution. The
  reservation is `quantity x limitPrice` (+ fees, + FX if needed).
- **Stop (stop-loss):** dormant until the market trades through the stop price, then becomes a market order.
- **Stop-limit:** when triggered, becomes a limit order (protects price, may not fill).
- **Trailing stop:** stop price follows the market by a fixed amount or percentage.

Stop orders are either held at the venue (if supported) or **held by the broker** and triggered from its
own price feed. The second option makes the broker's price pipeline part of order correctness, which is
an interesting design discussion (same matching problem as price alerts, design 03, but with stricter
latency and auditability).

**Time in force (TIF)**
- **DAY:** expires at the end of the trading session.
- **GTC (good till cancelled):** stays until filled or cancelled; brokers usually cap it (e.g. N days).
- **GTD:** good till a date.
- **IOC (immediate or cancel):** fill what you can now, cancel the rest.
- **FOK (fill or kill):** fill all now or nothing.

**Retail-broker specifics**
- **Notional (amount-based) orders:** "buy EUR 100 of X" instead of "buy 3 shares". Needs fractional
  shares or rounding down to whole shares.
- **Extended hours:** some markets have pre-market/after-hours sessions with thinner liquidity; brokers
  often allow only limit orders there.

---

## 3. Order lifecycle end to end

```mermaid
sequenceDiagram
    autonumber
    participant C as Client app
    participant B as Broker (Acme)
    participant X as Executing broker / venue
    participant CCP as CCP (clearing)
    participant CSD as CSD / custodian
    C->>B: Place order
    B->>B: Pre-trade checks (KYC status, appropriateness, buying power, instrument tradable, price collars)
    B->>X: Route order (FIX NewOrderSingle)
    X-->>B: Ack (ExecutionReport: New)
    X-->>B: Fill(s) (ExecutionReport: PartiallyFilled / Filled)
    B-->>C: Order status + contract note (confirmation)
    Note over B: Book trade: positions, cash, fees, FX
    B->>B: Regulatory transaction report (EU: by end of next working day)
    X->>CCP: Trade cleared (novation, netting)
    CCP->>CSD: Settlement instructions
    CSD-->>B: Settled on T+1 / T+2 (delivery versus payment)
    B->>B: Reconcile trades with venue, holdings with custodian, cash with bank
```

The Acme states map onto the first half: `NEW` (recorded) -> `VALIDATED` (pre-trade checks and cash
reservation done) -> `ROUTED` (sent to the venue) -> `PARTIALLY_FILLED` -> `FILLED`, or `CANCELLED` /
`REJECTED`. **Settlement is a separate lifecycle** of the trade (pending settlement -> settled / failed),
not of the order: the client sees the position immediately after the fill, but the shares are only
delivered at settlement. That is why brokers distinguish *trade-date* positions from *settlement-date*
positions, and why "cash available to withdraw" can be lower than "cash available to trade".

**Pre-trade checks** you should name: account status and KYC, product appropriateness/knowledge test for
complex products, buying power or sellable quantity, instrument status (tradable, not suspended, available
in the client's country), price reasonableness (fat-finger collars), order size limits, market open.

---

## 4. Execution venues and routing

- **Regulated markets / exchanges** (e.g. Xetra, NYSE, Nasdaq): central limit order books, auctions at
  open and close, volatility interruptions.
- **MTFs** (EU multilateral trading facilities) and **ATSs** (US alternative trading systems): other
  multilateral venues.
- **Systematic internalisers (EU) / market makers and wholesalers (US):** firms that trade against client
  orders on their own account. Many retail brokers route to one or a few such counterparties for cost and
  simplicity.
- **Executing broker:** a retail broker often has no direct exchange membership; it sends orders to an
  executing broker that has. Connectivity is typically **FIX**.

Routing decides where an order goes (a smart order router compares venues on price, cost, likelihood of
execution). What matters for design: routing is an **external, stateful, sequenced conversation** (FIX
sessions with sequence numbers and resend requests), the venue is the **source of truth for executions**,
and you must reconcile your order book against the venue's daily.

**Market hours.** Each venue has its own sessions, auctions, half-days and holidays. US equities regular
session: 09:30-16:00 New York time. Xetra continuous trading: 09:00-17:30 Frankfurt time. Store calendars
as reference data with time zones; never hard-code. Orders received while closed are either rejected or
queued for the next open (a product decision with risk implications: news overnight can move the opening
price far from what the client saw).

---

## 5. Settlement (T+1 / T+2)

- **T+n** = trade date plus *n* business days until securities and cash are exchanged.
- **United States:** moved to **T+1 on 28 May 2024** (verified, SEC).
- **European Union:** currently **T+2**; moves to **T+1 on 11 October 2027** (verified, ESMA).
- **United Kingdom:** currently T+2; moves to **T+1 on 11 October 2027** (verified, FCA).
- **CCP (central counterparty):** becomes buyer to every seller and seller to every buyer (novation),
  nets obligations, and manages default risk through margin.
- **CSD (central securities depository):** where securities are held and settled, typically delivery
  versus payment (DvP).
- **Settlement fails:** a counterparty does not deliver. In the EU, CSDR settlement discipline imposes cash
  penalties for late settlement; brokers need fail tracking and buy-in handling.

Design consequences: settlement dates need **per-market business-day calendars**; a cross-border trade
(EU client buying a US share) mixes settlement cycles and FX settlement (the FX trade may settle on a
different cycle than the stock); shorter cycles compress the time to fix breaks, so automation and
same-day reconciliation become mandatory rather than nice-to-have.

---

## 6. Custody and client assets

- Client securities are usually held in **omnibus accounts** at a custodian/CSD in the broker's name on
  behalf of clients; the broker's **internal books** say which client owns what. (Segregated per-client
  accounts exist but cost more.)
- Client assets must be **segregated** from the firm's own assets, protected in insolvency, and
  **reconciled** daily: internal books vs custodian statement. A difference is a **break** with an
  owner and an ageing SLA.
- Investor compensation schemes exist (EU directive minimum, UK FSCS, US SIPC) with limits per client:
  check current amounts for the country in question.
- The internal books are a **ledger**: positions and cash should be derived from immutable, double-entry
  journal entries (fill, fee, FX conversion, dividend, transfer), not mutated in place. A balance is a
  cached sum of entries.

---

## 7. Corporate actions

Events decided by the issuer that change holdings or pay cash.

- **Mandatory:** cash dividend, stock split / reverse split, merger (shares converted), spin-off (new
  shares delivered), ISIN or name change.
- **Mandatory with options:** dividend in cash or in shares (scrip).
- **Voluntary:** tender offers, rights issues: the client must choose before a deadline.

Key dates for a dividend: **announcement**, **ex-date** (buy on or after it and you do not get the
dividend), **record date** (holders on the register get paid), **payment date**. The ex-date is derived
from the record date and the settlement cycle, which is why a settlement-cycle change shifts ex-dates.

Design consequences: a corporate-actions pipeline ingests announcements from a data vendor/custodian,
computes **entitlements per client** from positions at the right date, books cash or shares (with
withholding tax and FX), handles **fractional entitlements** (often "cash in lieu"), adjusts **open orders**
(a split changes the meaning of a limit price; brokers often cancel open orders on such events) and
**historical prices/charts**, and **price alerts** (design 03) set before a split.

---

## 8. Fractional shares

- The broker buys whole shares (or a block) and allocates fractions to clients in its internal books;
  the custodian sees whole shares in the omnibus account. The broker may hold an inventory "residual".
- Orders are often **aggregated**: many clients' notional orders are combined into one block order per
  instrument per batch window, and fills are allocated pro rata. This is how savings plans typically work
  (design 04).
- Consequences: precision (quantities need several decimal places; store as `NUMERIC`, round fractions
  consistently, track rounding residuals in a dedicated account), restrictions (fractions usually cannot
  be transferred to another broker; voting rights may not pass through), corporate actions on fractions,
  and best-execution questions for aggregated orders (every client in the batch gets the same average price).

---

## 9. Best execution, PFOF and conflicts of interest

- **EU (MiFID II, Article 27):** firms must take all sufficient steps to obtain the best possible result
  for clients, considering price, costs, speed, likelihood of execution and settlement, size and nature of
  the order. For retail clients the deciding measure is **total consideration** (price plus all costs).
  Firms need an execution policy and must monitor execution quality.
- **Payment for order flow (PFOF):** under the MiFIR review (Article 39a) investment firms may not receive
  payment from third parties for routing client orders. Member states could exempt firms for domestic clients,
  but that exemption ran only until **30 June 2026** (verified, ESMA). So in the EU it is now prohibited.
- **US:** FINRA Rule 5310 (best execution, reasonable diligence), Regulation NMS (including order protection
  across venues), and disclosure rules on execution quality (Rule 605) and order routing (Rule 606). PFOF is
  permitted in the US subject to disclosure.

Design consequences: keep evidence. Store the market data snapshot (best bid/offer) at order receipt and
at execution, the routing decision and its inputs, timestamps with adequate precision, so you can prove
execution quality later.

---

## 10. Market data

- **Level 1:** best bid/offer and last trade. **Level 2:** order book depth. **Trades/ticks:** every print.
- **Real-time vs delayed:** exchanges license real-time data, typically per user and per usage type
  (display vs non-display); delayed data (often around 15 minutes) is cheaper or free. Licensing shapes the
  architecture: you must know **who saw which data** (entitlements) and report usage.
- **Consolidated data:** the US has a consolidated feed across exchanges; the EU is introducing consolidated
  tapes under the MiFIR review (check the current status per asset class).
- **Volumes:** a full feed for a large market can be hundreds of thousands of updates per second at peaks;
  a retail app needs **conflated** data (latest price per instrument at a fixed rate), which changes the
  problem from "process every tick" to "fan out the latest state" (design 02).
- **Corporate actions and market data meet** in adjusted price history (splits, dividends).

---

## 11. Regulation at headline level

You are not expected to be a lawyer; you are expected to know which requirements shape systems.

| Area | Headline | System impact |
|------|----------|---------------|
| MiFID II / MiFIR (EU) | Investor protection, appropriateness/suitability, costs and charges disclosure, best execution, transaction reporting, record-keeping | Appropriateness checks before trading complex products, cost disclosures before and after trades, transaction reports to the regulator (generally by end of next working day), multi-year audit trail of orders and communications |
| PRIIPs (EU) | Key Information Document for packaged retail products (including many ETFs) | Must be shown before purchase: a product catalogue with documents per language and a "has seen KID" record |
| CSDR (EU) | Settlement discipline | Fail tracking, penalties, buy-ins |
| DORA (EU) | Digital operational resilience; applies from 17 January 2025 | ICT risk management, incident reporting, resilience testing, third-party (cloud) risk |
| GDPR (EU) | Personal data protection | Data minimisation, residency choices, right to erasure vs legal retention (retention wins for regulated records) |
| AML/KYC | Customer due diligence, sanctions screening, transaction monitoring | Onboarding flows, screening on every relevant event, blocking states on accounts |
| US: SEC/FINRA | Broker-dealer rules, Reg BI (best interest for recommendations), best execution, net capital, SIPC | Similar evidence and reporting duties |
| Tax | Withholding on dividends, tax reporting per country | Per-country tax engine, annual statements |

The architectural pattern: **regulation is mostly about evidence**. Immutable event history, precise
timestamps, who-did-what audit logs, versioned reference data ("which fee schedule applied on that date?"),
and reproducible reports.

---

## 12. Glossary in one breath

ISIN (12-character instrument id), MIC (venue code), ticker (not unique across venues), lot/tick size,
bid/ask/spread, NBBO (US best bid/offer across venues), VWAP (volume-weighted average price),
slippage (fill vs expected price), contract note (trade confirmation), corporate action, ex-date,
omnibus account, CCP, CSD, DvP, T+1, break (reconciliation difference), buying power, sellable quantity,
fractional share, savings plan, KID, appropriateness test.
