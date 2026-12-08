# Design 03: Price alerts and notification service

> Prompt: "Users can set alerts like 'tell me when X goes above 200' or 'when X drops 5% today'.
> Design the alerting and notification system for millions of alerts."

---

## 1. Clarifying questions (and assumed answers)

| Question | Assumed answer |
|----------|----------------|
| Alert types? | Price crosses above / below a threshold; daily % change above / below; later: volume, news |
| One-shot or recurring? | One-shot by default; optional re-arm with a cooldown |
| How fast after the crossing? | Within a few seconds (p99 < 5 s from price to provider hand-off) |
| Channels? | Mobile push, email, in-app inbox. The inbox is the durable record |
| Preferences? | Per user: channels per notification category, quiet hours in the user's time zone, language |
| Delivery guarantee? | No alert silently lost; rare duplicate push tolerated but minimised; never spam |
| Is this the same notification-service as order fills? | Yes: alerts are one producer; order events (design 01) are another |
| Regulatory angle? | Alerts are information, not advice; templates must avoid recommendation language and be reviewed |

## 2. Requirements

**Functional**
1. CRUD alerts per user (limit per user, e.g. 200).
2. Detect threshold crossings on live prices; trigger each armed alert once.
3. Route notifications according to preferences, quiet hours, language; rate-limit per user.
4. Deliver to push/email/inbox; show history in the app.

**Non-functional**
- Scale: ~20 M active alerts, 10 k instruments, ~10 k price updates/s (conflated).
- Latency: p99 < 5 s crossing-to-provider.
- Exactly-once *triggering* per armed alert; at-least-once delivery with dedup.
- Burst tolerance: a market-wide drop can trigger hundreds of thousands of alerts within seconds.
- Availability: degraded mode delays notifications; it must not lose them.

## 3. Estimates

| Quantity | Assumption | Result | So what |
|----------|------------|--------|---------|
| Active alerts | 2 M users with alerts x 10 | **20 M** | ~100 B each in memory -> ~2 GB total: fits in memory across a few matcher instances |
| Alerts per instrument | 20 M / 10 k | 2 k average, **hot instruments 500 k** | data structure must be sublinear per tick, and hot keys must not block a partition |
| Price updates | conflated | ~10 k/s | the matcher's input rate |
| Naive scan cost | 10 k/s x 2 k alerts | 20 M comparisons/s, and 500 k/s on one hot instrument alone | scanning works on average but not for hot instruments; use sorted indexes |
| Triggers on a normal day | ~2% of alerts | ~400 k/day, ~5/s average | trivial on average |
| Triggers on a crash day | 30% of "below" alerts within minutes | **~3 M in ~10 min, bursts of 10 k+/s** | delivery must queue and rate-limit; providers have their own throughput limits |
| Alert CRUD | 2 M users, a few edits/day | < 100 writes/s | the alert store is not the bottleneck |

## 4. API

```http
POST   /v1/users/{userId}/alerts                 Idempotency-Key  -> 201 {alertId, status: ACTIVE}
GET    /v1/users/{userId}/alerts?cursor=..       -> page
PATCH  /v1/users/{userId}/alerts/{alertId}       If-Match: <version>  (change threshold, pause)
DELETE /v1/users/{userId}/alerts/{alertId}
GET    /v1/users/{userId}/notifications?cursor=..  -> inbox
PUT    /v1/users/{userId}/notification-preferences
```

```json
{ "isin": "US0378331005", "condition": "PRICE_ABOVE", "threshold": { "amount": "200.00", "currency": "USD" },
  "rearm": { "enabled": true, "cooldown": "PT24H" } }
```

At creation we store the **reference price** (current price). "Above 200" when the price is already 210
is rejected with a clear message (or offered as "below"), because "crossing" needs a side to cross from.

## 5. Data model

**Alert store** (DynamoDB fits: key-value, huge cardinality, simple patterns):

| Access pattern | Key design |
|----------------|-----------|
| User lists/edits own alerts | PK `USER#{userId}`, SK `ALERT#{alertId}` |
| Matcher loads all armed alerts for an instrument | GSI: PK `INSTR#{instrumentId}#{shard}`, SK `{condition}#{threshold}` (sparse: only ACTIVE alerts carry GSI attributes) |

Item: `alertId, userId, instrumentId, condition, threshold, currency, referencePrice, status (ACTIVE|TRIGGERED|PAUSED|DELETED), armVersion, cooldownUntil, version`.
The `#{shard}` suffix on the GSI key spreads hot instruments (500 k alerts) over several partitions.
Modelling depth: [../../04-dynamodb-nosql/](../../04-dynamodb-nosql/).

**Events**
- `alerts.v1` (key `instrumentId`): AlertArmed / AlertDisarmed, from the store's change stream (DynamoDB Streams or outbox).
- `prices.v1` (key `instrumentId`): from pricing-service, including per-interval **high/low**.
- `alerts.triggered.v1` (key `userId`): AlertTriggered `{alertId, armVersion, price, priceTime}`.

**Notification store**
- `notifications(notification_id PK, user_id, category, payload, created_at, status)`, `notification_id = "alert:{alertId}:{armVersion}"` (deterministic -> natural dedup).
- `deliveries(notification_id, channel) PK, status (PENDING|SENT|FAILED|SUPPRESSED|DEFERRED), attempts, provider_message_id`.
- `preferences(user_id PK, channels per category, quiet_hours {start, end, timeZone}, locale, max_push_per_hour)`.
- `device_tokens(user_id, token) PK, platform, last_seen`.

## 6. High-level architecture

```mermaid
flowchart LR
    app[App] -->|REST| as[alert-service]
    as --- ddb[(Alerts table<br/>DynamoDB)]
    ddb -. change stream .-> ka[[alerts.v1<br/>key=instrumentId]]
    ps[pricing-service] --> kp[[prices.v1<br/>key=instrumentId]]
    subgraph Matchers [alert-matcher: group on prices.v1, broadcast read of alerts.v1]
      m1[matcher 1<br/>in-memory sorted index<br/>per owned instrument]
      m2[matcher 2]
    end
    ka --> m1
    kp --> m1
    ka --> m2
    kp --> m2
    m1 -->|conditional write ACTIVE->TRIGGERED| ddb
    m1 --> kt[[alerts.triggered.v1<br/>key=userId]]
    m2 --> kt
    orders[[orders.v1 / executions.v1]] --> ns
    kt --> ns[notification-service<br/>dedup, preferences, quiet hours,<br/>rate limit, templates]
    ns --- nsdb[(notifications, deliveries,<br/>preferences)]
    ns --> q1[[push queue]]
    ns --> q2[[email queue]]
    ns --> inbox[(in-app inbox)]
    q1 --> pw[push workers] --> apns[(APNs / FCM)]
    q2 --> ew[email workers] --> esp[(email provider)]
    sched[deferred-delivery scheduler] --> ns
```

**Getting alert changes to the right matcher.** Each matcher owns a set of `prices.v1` partitions (consumer
group) and must see every alert change for the instruments in them. Two ways:
1. **Co-partitioning:** `alerts.v1` with the same key and partition count, and an assignment that gives
   partition *i* of both topics to the same instance. The range assignor does that when counts match;
   sticky/cooperative assignors do not promise it; Kafka Streams guarantees it for co-partitioned inputs.
   Works, but couples you to an assignor and to equal partition counts forever.
2. **Broadcast the small stream (chosen):** alert changes are < 100 events/s, so every matcher reads *all*
   of `alerts.v1` (outside the group, e.g. manual assignment of all partitions) and keeps only the instruments
   whose price partitions it currently owns. Same trick as design 02: when a stream is small, broadcasting
   beats clever routing. It also leaves the price consumer group free to use cooperative rebalancing.

## 7. Sequence diagrams

### Trigger and deliver

```mermaid
sequenceDiagram
    autonumber
    participant PS as pricing-service
    participant M as alert-matcher
    participant DB as Alerts table
    participant K as alerts.triggered.v1
    participant N as notification-service
    participant Q as push queue
    participant W as push worker
    participant P as APNs/FCM
    PS->>M: AAPL interval low 196.80 high 200.40 last 200.10
    M->>M: range query "above" index: thresholds in (p0 = last evaluated 199.10, high 200.40] -> alerts A1, A2
    M->>DB: conditional update A1: status ACTIVE->TRIGGERED if armVersion = 3
    DB-->>M: ok
    M->>K: AlertTriggered(A1, armVersion 3)
    K->>N: AlertTriggered
    N->>N: insert notification "alert:A1:3" (dup -> stop)
    N->>N: preferences: push+inbox, not in quiet hours, under rate limit
    N->>Q: deliver(push, notificationId)
    Q->>W: job
    W->>P: send (collapse id = notificationId)
    P-->>W: accepted
    W->>N: delivery SENT
```

### Quiet hours

```mermaid
sequenceDiagram
    participant N as notification-service
    participant S as deferred scheduler
    participant I as inbox
    N->>N: user in quiet hours (22:00-07:00 Europe/Madrid)
    N->>I: write to inbox immediately (silent)
    N->>S: schedule push at 07:00 local (or digest)
    S-->>N: 07:00: release deferred notifications for user
    N->>N: collapse N deferred alerts into one digest push
```

## 8. Deep dives

### 8.1 Matching efficiently: a range query, not a scan

Per instrument the matcher keeps two sorted maps:
- `above: NavigableMap<BigDecimal threshold, List<AlertRef>>`
- `below: NavigableMap<BigDecimal threshold, List<AlertRef>>`

On a new price interval with previous evaluated price `p0` and new interval `[low, high]`:
- If `high > p0`: triggered "above" alerts are `above.subMap(p0, false, high, true)`: thresholds crossed upwards.
- If `low < p0`: triggered "below" alerts are `below.subMap(low, true, p0, false)`.
- Remove triggered (one-shot) entries; set `p0 = last`.

Cost: `O(log n + k)` per instrument per tick, where `k` is the number of triggered alerts. A hot instrument
with 500 k alerts costs a few comparisons per tick unless the price actually crosses many thresholds.

**Why high/low and not just last:** conflation keeps only the latest price per interval. A spike through the
threshold and back within one second would be invisible in `last`. Pricing-service publishes the interval
high/low so no crossing is lost.

**Daily % change alerts** are threshold alerts in disguise: "AAPL -5% today" = "below prevClose x 0.95",
computed once per day at the open (prevClose changes daily, so these alerts are re-indexed each morning).

**Noise near the threshold (flapping):** re-armable alerts get a **cooldown** and optional **hysteresis**
(re-arm only after the price moves back by X% across the threshold), otherwise a stock oscillating around
200.00 sends a push every second.

### 8.2 Exactly-once triggering

Duplicates come from: Kafka redelivery after a matcher crash, two matchers briefly owning the same partition
during a rebalance, and replay after recovery. The guard is in the **store**, not in memory:

```text
UpdateItem alert A1
  SET status = TRIGGERED, triggeredAt = :t, triggerPrice = :p
  CONDITION status = ACTIVE AND armVersion = :v
```
Only one writer can win the condition. Only the winner publishes `AlertTriggered`. If the matcher crashes
after the conditional write but before publishing, the redelivered price finds the alert already TRIGGERED
with no event emitted. To close that gap, publish via an **outbox**: the change stream of the alerts table
emits `AlertTriggered` from the status change itself, so "write status" and "emit event" are one action.

Re-arming increments `armVersion`, so a new crossing is a new identity: `alert:{alertId}:{armVersion}`.

### 8.3 Notification pipeline: dedup, preferences, quiet hours, rate limits

Steps in notification-service, each idempotent:
1. **Dedup:** insert `notification_id` (deterministic) -> conflict means already handled.
2. **Resolve preferences** (cached per user, invalidated on change): channels for category `PRICE_ALERT`.
3. **Quiet hours** in the user's **IANA time zone** (DST-aware): write to inbox now; push either deferred to the
   end of quiet hours or suppressed, per user choice. Deferred items are stored with `deliver_after` and
   released by a scheduler (same pattern as design 04).
4. **Rate limit per user** (token bucket, e.g. 10 pushes/hour): over the limit -> fold into a digest.
5. **Render** the template in the user's locale; number and currency formatting per locale.
6. **Enqueue** one job per channel with the `notification_id`.

Channel workers:
- Push: send with the provider's collapse identifier set to `notification_id`, so a retried send replaces
  rather than duplicates on the device where the provider supports it. Retry on 5xx/timeouts with backoff;
  remove tokens the provider reports as invalid.
- Email: providers rarely deduplicate; accept rare duplicates on retry after an ambiguous timeout, or use the
  provider's idempotency feature if it offers one.
- Inbox: a DB insert keyed by `notification_id` (idempotent), which is the durable truth the app shows.

### 8.4 Delivery guarantees, stated precisely

- **Triggering:** exactly once per armed alert (conditional write + change stream).
- **Internal pipeline:** at-least-once with dedup by `notification_id` -> exactly-once effect in our stores.
- **To the device:** best effort. Push providers accept the message; they do not guarantee display (device
  offline long enough, app uninstalled, OS throttling). That is why the inbox exists and why the app syncs it
  on open. Say this explicitly: "I cannot guarantee a push is seen; I guarantee it is recorded and retried."

### 8.5 Burst handling on a crash day

- Matchers are not the bottleneck (range queries); the burst moves downstream.
- `alerts.triggered.v1` absorbs it (log = buffer). Notification-service scales consumers up to the partition
  count; channel queues absorb the rest.
- Push workers respect provider throughput limits (rate limiter towards the provider) and prioritise
  categories: **order fills and security notifications before price alerts**. Separate queues per priority,
  not one FIFO, so a million price alerts never delay "your order was filled".
- Per-user digesting turns "12 of your alerts triggered" into one push.

### 8.6 Matcher state: bootstrap and rebalance

- On partition assignment, the matcher loads armed alerts for those partitions' instruments from the GSI
  (parallel queries per shard). Its broadcast reader of `alerts.v1` keeps running throughout; changes that
  race with the load are applied idempotently by comparing the alert `version`, so a change seen both in the
  load and in the stream is applied once, and an older stream event never overwrites a newer loaded state.
- Per instrument it also needs `p0`, the last evaluated price: checkpointed with the consumer offset (e.g. in a
  small table or a compacted topic), so after a restart the first new interval is compared against the right
  baseline and a gap move during the outage still counts as a crossing.
- Load time is the recovery time: ~2 GB across instances, a few hundred MB per instance -> tens of seconds.
  Use cooperative rebalancing / static membership to avoid full reshuffles on every deploy.

### 8.7 Corporate actions and market closures

- A 4:1 split makes every threshold on that instrument meaningless: adjust thresholds (divide by 4) and the
  reference price in a pre-open batch, and notify users of the adjustment; or disable with a message. Decide
  per action type.
- No ticks when markets are closed. The first interval after the open can gap through many thresholds:
  correct behaviour is to trigger them (the price did cross), with the opening price in the message.
- Halted instruments: no triggers on stale prices; resume on the first valid tick.

## 9. Failure scenarios

| Failure | Effect | Why it is safe / mitigation |
|---------|--------|-----------------------------|
| Matcher instance dies | Its partitions pause for the rebalance + index load | New owner reloads from store, resumes from offset; conditional writes stop double triggers |
| Two matchers own a partition briefly | Both detect the same crossing | Conditional write: one wins |
| Price feed stale | No triggers | Freshness alert; never trigger on prices flagged stale or rejected by the spike filter |
| Bad tick | False triggers to many users | Spike filter upstream; optional confirmation rule for very large moves (require 2 consecutive intervals) |
| alerts table throttled | Conditional writes slow, triggers lag | Capacity mode/auto scaling, backoff; triggers are delayed not lost (offset not committed) |
| notification-service down | Triggered events accumulate in Kafka | Consumer lag alert; no loss |
| Push provider outage | Push jobs fail | Retry with backoff, DLQ after N attempts; inbox still has it; optional fallback channel per preference |
| Preferences cache stale | Push during newly-set quiet hours | Invalidate on change event; short TTL as a bound |
| Duplicate push after ambiguous timeout | User sees two | Collapse id where supported; accepted residual risk |
| Crash-day burst | Delays | Priority queues, provider rate limiting, digests; SLO for price alerts relaxed during bursts by design |

## 10. Trade-offs considered and rejected

| Option | Why rejected / when it would win |
|--------|----------------------------------|
| Scan all alerts of an instrument per tick | Fine for 2 k alerts, not for 500 k on a hot instrument; sorted index is barely more complex |
| Database query per tick ("SELECT alerts WHERE threshold BETWEEN ...") | 10 k queries/s against the store for mostly empty results; in-memory index wins |
| Evaluate alerts in pricing-service | Couples a latency-critical, licensed data pipeline to a user feature; separate scaling and failure domains |
| Single FIFO queue for all notifications | Price-alert bursts would delay fill notifications |
| Exactly-once delivery to devices | Not achievable with external push providers; record + retry + collapse is the honest design |
| SQL for alerts | Works at this size; DynamoDB chosen for the key-value access patterns, effortless scaling and the change stream. With SQL, use an outbox + CDC for the same effect |
| Per-alert scheduled polling | Wasteful and slow; event-driven matching is the natural fit |

## 11. Evolution

- **More alert types** (volume spikes, 52-week highs, news, earnings): generalise to a rule engine with
  per-type indexes; keep "threshold on a scalar per instrument" as the fast path.
- **Broker-held stop orders** reuse the matcher, with stricter latency, audit of the triggering price, and the
  order-service as consumer instead of notification-service.
- **Smart delivery:** per-user best channel, engagement-based throttling, A/B tested templates.
- **New country:** locale-specific templates, regulatory review of wording, regional push credentials,
  data residency for notification history.

## 12. Two-minute spoken summary

> "There are two problems: matching twenty million alerts against ten thousand price updates per second,
> and delivering the results respectfully. Alerts live in a key-value store keyed by user, with a sparse
> index by instrument for loading. Prices are on a topic keyed by instrument, so each matcher instance owns a
> set of instruments; alert changes are a tiny stream that every matcher reads in full and filters. Per
> owned instrument a matcher keeps two
> sorted maps of thresholds, one for 'above' and one for 'below'. A price update becomes a range query between
> the previous price and the interval's high or low, so a hot instrument with half a million alerts costs a
> logarithmic lookup, and using the high and low means conflation never hides a crossing. Triggering is a
> conditional write from ACTIVE to TRIGGERED with an arm version, so redeliveries or two matchers during a
> rebalance cannot double-trigger, and the table's change stream emits the event. Notification-service
> deduplicates by a deterministic notification id, applies preferences, quiet hours in the user's time zone,
> per-user rate limits and digests, and puts jobs on per-channel, per-priority queues so fills are never stuck
> behind a burst of price alerts. Delivery to devices is best effort by nature, so the in-app inbox is the
> durable record and pushes use collapse ids to minimise duplicates."
