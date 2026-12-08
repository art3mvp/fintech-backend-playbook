# Design 02: Real-time portfolio valuation

> Prompt: "While a client has the app open, show the value of their portfolio, each position and
> today's profit and loss, updating in real time. Positions can be in several currencies."

---

## 1. Clarifying questions (and assumed answers)

| Question | Assumed answer |
|----------|----------------|
| What counts as "real time"? | Visible update within ~1-2 s of a price change; sub-second is not needed for a retail portfolio view |
| Which price for valuation? | Last trade price during the session, official close outside it; mid/bid is a documented product choice (see 8.3) |
| Base currency? | The account's base currency (EUR for most clients); positions in USD, GBP, CHF... converted with live FX |
| Which numbers? | Total value, per-position value, daily P&L (absolute and %), split of P&L into price and FX effect as a stretch goal |
| Only open apps? | Real-time only for connected clients; everyone gets an end-of-day valuation for charts and statements |
| Watchlists too? | Yes, the same stream carries prices of watched instruments |
| Is this value used for trading decisions? | No. Display only. Buying power and margin are computed by portfolio-service from the source of truth |

## 2. Requirements

**Functional**
1. Snapshot of the portfolio valuation on app open (REST).
2. Live updates of total, positions and daily P&L while connected (stream).
3. Correct multi-currency conversion into the base currency.
4. Show staleness: each price carries its timestamp; stale prices are flagged.
5. End-of-day valuation history for all accounts (charts, statements).

**Non-functional**
- Freshness: p99 price-to-screen < 2 s.
- Scale: 200 k concurrent connections at peak (see estimates), 4 M accounts for EOD.
- Availability: degrade to "last known values, marked stale" rather than error.
- Consistency: eventual; but **never** combine a post-split quantity with a pre-split price (no absurd values).
- Cost-aware: market data licensing and egress matter.

## 3. Estimates

| Quantity | Assumption | Result | So what |
|----------|------------|--------|---------|
| Concurrent connected clients (peak) | 5% of 4 M accounts at the open | **200 k** | ~10-20 gateway instances depending on per-instance connection capacity (measure) |
| Positions per account | average 8, long tail to hundreds | 1.6 M live positions | fits in memory across the gateway fleet |
| Instruments held by anyone | ~5 k of a 10 k universe | | the set of prices we must track |
| Raw market data rate | full L1 feeds at peak | 10^5+ updates/s | must be conflated upstream; nobody's eye sees 100 updates/s |
| Conflated price rate | 1 update/s per active instrument | **~10 k msgs/s**, ~200 B each = ~2 MB/s | small enough that **every gateway can consume every price** |
| FX rates | ~50 currency pairs, 1/s | 50 msgs/s | trivial |
| Outbound to clients, naive | 200 k clients x 8 positions x 1/s | 1.6 M msgs/s | too chatty |
| Outbound to clients, conflated per client | 1 frame per client per second | **200 k frames/s**, ~300 B = ~60 MB/s | the real design target |
| EOD valuation | 4 M accounts x 8 positions | 32 M multiplications | trivial CPU; it is an I/O (bulk read) problem |

The number that shapes the design: **10 k conflated prices/s is small**. That means we do not need a
pub/sub topic per instrument with subscription routing: each gateway can hold all prices in memory and
compute locally for its own connected sessions.

## 4. API

```http
GET /v1/accounts/{accountId}/portfolio/valuation        -> 200 snapshot (positions, prices, fx, totals, asOf)
GET /v1/accounts/{accountId}/portfolio/history?from=..&to=..&granularity=DAY  -> EOD series
WS  /v1/stream   (auth on connect; one socket per app instance)
```

Stream protocol (JSON for readability; a compact binary encoding is a later optimisation):
```json
// client -> server
{ "op": "subscribe", "channels": ["portfolio:acc-123", "watchlist:acc-123"] }
// server -> client: first a snapshot, then deltas with a per-channel sequence number
{ "ch": "portfolio:acc-123", "type": "snapshot", "seq": 1, "asOf": "2026-12-08T14:31:07Z",
  "baseCurrency": "EUR", "total": "15234.18", "dayPnl": "-84.20",
  "positions": [{ "isin": "US0378331005", "qty": "12.5", "price": "189.95", "ccy": "USD",
                  "fx": "0.9213", "value": "2187.47", "priceTime": "2026-12-08T14:31:06Z", "stale": false }] }
{ "ch": "portfolio:acc-123", "type": "delta", "seq": 2, "total": "15240.02", "dayPnl": "-78.36",
  "positions": [{ "isin": "US0378331005", "price": "190.42", "value": "2192.89" }] }
```
Why WebSocket and not SSE: the client changes subscriptions as the user navigates (portfolio, watchlist,
instrument detail) and sends heartbeats; one bidirectional socket fits. SSE would work for a fixed channel set.

Gap handling: the client checks `seq`; on a gap or reconnect it asks for a fresh snapshot. Deltas are an
optimisation over snapshots, never the only source of truth.

## 5. Data model

- **Positions read model** (owned by portfolio-service, read by everyone): `(account_id, isin) -> quantity, avg_cost, position_version`, plus `account -> base_currency`. Published as `PositionChanged` on `positions.v1` (key `accountId`).
- **Prices**: `prices.v1` keyed by `instrumentId`, a **compacted** topic (keeps the latest value per key, so a new consumer can bootstrap the full latest-price map). Value: `{instrumentId, last, bid, ask, prevClose, currency, priceTime, sequence, status (TRADING|HALTED|CLOSED)}`. FX rates are published the same way with ids like `FX:USDEUR`.
- **Gateway in-memory state** (per instance):
  - `Map<InstrumentId, PriceState>` - all prices (~10 k entries).
  - `Map<CurrencyPair, FxRate>`.
  - `Map<SessionId, SessionState>` where `SessionState` = account positions, subscriptions, last sent frame, dirty flag, outbound buffer.
  - Reverse index `Map<InstrumentId, Set<SessionId>>` - which sessions to mark dirty when a price moves.
- **EOD valuations**: `daily_valuations(account_id, valuation_date) PK, base_currency, total, day_pnl, ...`; large (4 M rows/day ~ 1.5 B/year): DynamoDB with `accountId` partition key and date sort key, or a partitioned SQL table by month. Access pattern is always "one account, date range" -> key-value fits well.

## 6. High-level architecture

```mermaid
flowchart LR
    vendor[(Market data vendor<br/>L1 feeds)] --> ps[pricing-service<br/>normalise, validate, conflate]
    fxv[(FX rate source)] --> ps
    ps --> kp[[prices.v1<br/>compacted, key=instrumentId]]
    pf[portfolio-service] --> kpos[[positions.v1<br/>key=accountId]]
    pf --- prm[(positions read model)]
    subgraph Gateways [stream-gateway fleet, N instances]
      g1[gateway 1<br/>all prices in memory<br/>sessions + valuation]
      g2[gateway 2]
    end
    kp --> g1
    kp --> g2
    kpos --> g1
    kpos --> g2
    g1 -->|snapshot on connect| prm
    lb[L4/WebSocket-aware LB] --> g1
    lb --> g2
    app[Apps] <-->|WebSocket| lb
    app -->|REST snapshot| api[valuation API] --> prm
    kp --> api
    eod[EOD valuation batch] --> prm
    eod --> close[(closing prices + FX)]
    eod --> dv[(daily_valuations)]
```

Key decision: **valuation is computed in the gateway that holds the connection**, with a shared Java
library (`ValuationCalculator`) also used by the REST snapshot API and the EOD batch. One implementation,
three call sites, so the three numbers always agree.

## 7. Sequence diagrams

### Connect, snapshot, then deltas

```mermaid
sequenceDiagram
    autonumber
    participant A as App
    participant G as stream-gateway
    participant P as positions read model
    participant K as Kafka (positions.v1)
    A->>G: WebSocket connect (token) + subscribe portfolio
    G->>G: start buffering positions.v1 events for this account
    G->>P: load positions (returns position_version per row)
    P-->>G: positions @ versions
    G->>G: apply buffered events with version > loaded version
    G->>G: compute valuation from in-memory prices + FX
    G-->>A: snapshot seq=1
    K-->>G: PositionChanged (fill) v=42
    G->>G: update session, mark dirty
    Note over G: every 1 s: for dirty sessions, compute delta, send
    G-->>A: delta seq=2
```

### Price tick to screen

```mermaid
sequenceDiagram
    participant V as Vendor feed
    participant PS as pricing-service
    participant K as prices.v1
    participant G as gateway (each instance)
    participant A as App
    V->>PS: tick AAPL 190.40, 190.41, 190.42 (many/s)
    PS->>PS: validate (spike filter), keep latest per instrument
    PS->>K: every 1 s: AAPL 190.42 @ t
    K->>G: AAPL 190.42
    G->>G: price map update, reverse index -> mark sessions holding AAPL dirty
    G->>G: flush tick (1 Hz): recompute dirty sessions, build deltas
    G-->>A: delta (only changed fields)
```

## 8. Deep dives

### 8.1 Fan-out: where to compute, and how not to drown

Options:
1. **Per-user valuation service + per-user topic/pub-sub** to gateways: central compute, but you create
   200 k "channels" and a routing problem between valuation nodes and the gateway holding the socket.
2. **Client-side valuation:** server streams positions + instrument prices; the app multiplies. Cheapest
   server-side, but the formula (FX conversion, rounding, P&L definition, corporate-action adjustments) is
   duplicated in iOS, Android and web, and changing it needs app releases. Risky for numbers that clients
   screenshot and complain about.
3. **Compute in the gateway (chosen):** each gateway consumes all prices (cheap, ~2 MB/s) and positions,
   and values only its own sessions. No cross-node routing, no stickiness needed, horizontal scaling by
   adding gateways.

Making it efficient:
- **Reverse index** `instrument -> sessions` so a tick touches only affected sessions.
- **Dirty flag + periodic flush** (e.g. 1 Hz, or 2 Hz for the instrument-detail screen): N ticks within a
  second become one frame per session (**conflation**). The flush loop is the only place frames are built,
  so CPU is bounded by `sessions x flush rate`, not by tick rate.
- **Deltas** only for changed positions; a full snapshot periodically or on request.
- **Virtual threads** are a good fit for many mostly-idle connections in a servlet/blocking stack; or use
  a non-blocking WebSocket server. Either way the hot path is in-memory arithmetic.

### 8.2 Backpressure and slow clients

- Each session has a **bounded outbound buffer**. Because frames are conflated, a slow client only ever
  needs the *latest* frame: if the previous frame is still unsent, replace it instead of queueing.
- If the socket stays unwritable beyond a threshold, **disconnect** the client; it will reconnect and
  resnapshot. Unbounded buffers per connection are how gateway nodes die at the market open.
- **Reconnect storms:** when a gateway dies or deploys, its 20 k clients reconnect at once. Clients use
  exponential backoff with **jitter**; the LB uses slow start for new instances; deploys drain connections
  gradually (close a few percent per second with a "reconnect" message).

### 8.3 Multi-currency valuation

For position *i* held in instrument currency `c_i` and an account base currency `B`:

```
value_i(B)  = quantity_i x price_i(c_i) x fx(c_i -> B)
total(B)    = sum of value_i(B)                          (+ cash balances converted the same way)
dayPnl(B)   = total_now(B) - total_prevClose(B) - netFlowsToday(B)
```

- `total_prevClose` uses **yesterday's close price and yesterday's closing FX rate**, and today's start-of-day
  quantities. `netFlowsToday` removes the effect of today's buys/sells/deposits (buying EUR 1,000 of a stock is
  not a EUR 1,000 profit).
- **Price effect vs FX effect** (stretch): for a USD stock and a EUR investor,
  `priceEffect = qty x (p_now - p_prev) x fx_prev` and `fxEffect = qty x p_now x (fx_now - fx_prev)`; they
  sum to the total change. Clients love seeing "your stock went up but the dollar fell".
- **Cross rates:** source a rate for each currency against a pivot (USD or EUR) and derive crosses
  (`GBP->CHF = GBP->USD x USD->CHF`); document the pivot; small rounding differences vs a direct quote are expected.
- **Precision:** `BigDecimal` throughout, with a fixed internal scale/MathContext; round to the currency's minor
  unit **only for display**. Sum unrounded values, then round the total (sum of rounded values differs).
- **Which price:** last trade is intuitive, but illiquid instruments may not have traded for hours. Options:
  last, mid, bid ("what you could sell for"). Choose one, document it in the product, and show `priceTime`.
- **Market closed:** use the official close; weekend values are Friday's close with Monday-morning FX moving
  the EUR value of a US portfolio: that surprises users, so show both components.

Money and FX handling in depth: [../../10-multicurrency-and-localization/](../../10-multicurrency-and-localization/).

```java
// The core of the shared calculator: pure, deterministic, unit-testable.
record PositionValue(String isin, BigDecimal quantity, Money price, BigDecimal fxToBase, Money value) {}

static Money valueInBase(BigDecimal quantity, Money price, BigDecimal fxToBase, Currency base) {
    BigDecimal amount = quantity.multiply(price.amount()).multiply(fxToBase); // no rounding yet
    return new Money(amount, base);
}

static Money total(List<PositionValue> values, Currency base) {
    BigDecimal sum = values.stream().map(v -> v.value().amount()).reduce(BigDecimal.ZERO, BigDecimal::add);
    return new Money(sum.setScale(base.getDefaultFractionDigits(), RoundingMode.HALF_EVEN), base); // round once
}
```

### 8.4 Caching

- **Prices:** pushed into memory; no TTL caching. The compacted topic is the bootstrap cache for a new gateway.
- **Positions:** loaded once per session from the read model, then kept fresh by events. For the REST API,
  cache positions per account in Redis with **versioned keys** or event-driven invalidation from `positions.v1`.
- **Valuations:** not cached; they are cheap to compute and change every second. Caching them would only add
  staleness. This is a good thing to say: "cache the expensive and stable input, compute the cheap volatile output".
- **Instrument reference data** (currency, name, tick size): long-lived cache, invalidated by reference-data events.

### 8.5 Position/price consistency and corporate actions

- Snapshot + stream race: load positions with versions, buffer stream events during load, apply only
  versions above the snapshot (sequence diagram above). Same pattern for prices with `sequence`.
- **Stock split 4:1 overnight:** quantity x4, price /4. If the gateway applies the new price before the new
  quantity, the client sees a 75% loss. Mitigations: corporate actions are applied **before the session**
  (positions and the reference "prevClose" adjusted in a batch), prices on `prices.v1` carry a
  `corporateActionEpoch`, and the calculator refuses to combine a position and price from different epochs
  (show "updating" instead).
- **Bad ticks:** pricing-service rejects ticks deviating more than X% from a reference (previous price,
  other source) unless confirmed by subsequent ticks or a second source. A single bad tick shown to 200 k
  clients becomes a support incident.

### 8.6 End-of-day valuation

- After the last relevant market closes and official closing prices and FX fixings are in, a batch values all
  4 M accounts with the same calculator.
- Partition the work by account ranges; read positions from a **replica** or a snapshot export, not the
  primary; write idempotently by `(account_id, valuation_date)` so reruns are safe.
- Late price corrections from the vendor -> rerun for affected instruments only (reverse index again).

## 9. Failure scenarios

| Failure | What the client sees | Mitigation |
|---------|----------------------|------------|
| Vendor feed down | Prices stop moving | Per-price `priceTime`, stale flag after N seconds during market hours; failover to secondary vendor if licensed |
| pricing-service down | Same as above | Multiple instances; consumers keep last values; alert on topic freshness (not just service health) |
| A gateway instance dies | Its clients disconnect | Jittered reconnect to other instances, resnapshot; no state lost because state is derived |
| Kafka consumer lag on gateways | Values lag | Lag alert; gateways can skip ahead for prices (only latest matters) but must not skip positions |
| positions.v1 lag after a fill | Order shows FILLED but portfolio still old quantity for a moment | On fill notification the app triggers a snapshot refresh; show "updating" |
| FX rate stale | EUR values off by FX movement | Last rate with stale marker; alert; never silently use 1.0 or a default rate |
| Bad tick | Huge temporary swing | Spike filter in pricing-service; epoch/sanity check in calculator |
| Split applied half-way | Absurd values | Epochs; corporate actions applied pre-session |
| Redis (REST cache) down | Slower snapshots | Fall back to the read model; circuit breaker so the DB is not stampeded |
| Reconnect storm after deploy | Brief spikes | Connection draining, slow start, client jitter |

## 10. Trade-offs considered and rejected

| Option | Why rejected / when it would win |
|--------|----------------------------------|
| Recompute every account on every tick (server-wide) | 4 M accounts but only 5% connected: wasted work. Real-time only for connected sessions; EOD for everyone |
| Topic or Redis pub/sub channel per user | 200 k channels, routing complexity; only needed if the raw price volume were too large for each gateway |
| Per-instrument pub/sub with subscription routing | Needed when the price universe is huge (e.g. options chains, full depth). At ~10 k msgs/s, broadcasting all prices is simpler |
| Client-side valuation | Cheaper, but formula duplicated across platforms and versions; harder to guarantee identical numbers |
| Unconflated tick streaming | Wasteful (eyes cannot read it), costs egress and battery; conflation is the product-correct behaviour |
| Caching valuations | Adds staleness to a cheap computation |
| Strong consistency between price and position stores | Not needed for display; epochs + versions prevent the dangerous combinations |

## 11. Evolution

- **10x connections:** more gateways; at some point each gateway consuming *all* positions events becomes
  wasteful: route connections by `accountId` hash to gateway groups that consume only their partitions.
- **Richer market data** (depth, options): move to per-instrument subscription routing (a dedicated
  market-data fan-out tier), keep valuation in gateways.
- **Intraday P&L charts:** sample valuations every N minutes for connected users, or derive from price
  history + position history on demand.
- **Entitlements:** real-time vs delayed prices per user (licensing): the gateway applies a delay buffer per
  entitlement class; usage reporting from connection logs.
- **Other asset classes:** funds valued at daily NAV, bonds with accrued interest and clean/dirty prices:
  the calculator becomes a strategy per asset class (sealed interface).

## 12. Two-minute spoken summary

> "Valuation is display data, so I optimise for freshness and graceful staleness, not strong consistency.
> Pricing-service ingests vendor feeds, filters bad ticks and conflates to about one update per instrument
> per second, publishing to a compacted topic keyed by instrument. That's roughly ten thousand messages per
> second, small enough that every stream-gateway instance can keep all prices and FX rates in memory. Each
> gateway holds the WebSocket connections of its clients, loads their positions on connect with versions,
> keeps them fresh from the positions topic, and values them locally with a shared calculator library that
> the REST snapshot API and the end-of-day batch also use, so all three agree. A reverse index from instrument
> to sessions marks affected sessions dirty on a tick, and a one-second flush sends one conflated delta per
> client, about two hundred thousand frames per second at peak instead of millions. Slow clients get only the
> latest frame and are disconnected if they stay stuck. Multi-currency values are quantity times price times
> FX into the base currency, in BigDecimal, rounded once for display, and daily P&L removes today's cash flows
> and can be split into price and FX effects. Failures degrade to last known values with timestamps, and
> corporate actions carry epochs so we never mix a post-split quantity with a pre-split price."
