# Runbook: order-service consumer lag on `executions.v1`

| Field | Value |
|---|---|
| Alerts | `FillsProcessedLate`, `ConsumerPartitionStuck`, `ConsumerLagGrowing` (Prometheus); `order-service-executions-time-lag-high` (CloudWatch) |
| Severity | page (stuck partition, late fills), ticket (slowly growing lag) |
| Owner | trading-core team |
| Customer impact | Fills are executed at the venue but orders stay `ROUTED` / `PARTIALLY_FILLED` in the app; positions and cash are not updated; customers may try to place the order again (double exposure). |
| Dashboard | Acme Invest / service overview -> row 3 "Async pipeline" (`application=order-service`) |
| Last reviewed | YYYY-MM-DD by <name> |

## 1. Confirm and size the impact (2 minutes)

1. Dashboard row 3: is lag on **one partition** or **all partitions**?
   - One partition, offset not moving -> go to **A. Poison message**.
   - All partitions growing, offsets moving -> go to **B. Consumer too slow**.
   - Lag flat at zero but alert from CloudWatch with missing data -> go to **C. Rebalance storm**.
2. Row 2 "Business": time-to-fill p99 and orders placed. Is anyone trading right now
   (market hours)? This decides urgency and whether to post a status-page note.
3. Post in the incident channel: "Investigating late fills on order-service, impact: <partitions>, since <time>."

## A. Poison message (one partition stuck)

Signals: `ConsumerPartitionStuck` firing, Logs Insights query 4 ("same offset failing") shows one
`(topic, partition, offset)` with many attempts, no `KafkaRecordsDeadLettered` increment.

1. Identify the record: topic, partition, offset, exception type from the logs.
2. Check whether the error handler is bounded: it should dead-letter after ~8 s of retries
   (`KafkaErrorHandlingConfig`). If the partition is stuck anyway, the handler is misconfigured or
   the exception is thrown outside it (e.g. deserialization without `ErrorHandlingDeserializer`).
3. **Mitigate first, fix later.** Options, in order of preference:
   1. Roll back the last deploy of order-service or of the PRODUCER (execution-service) if one
      happened in the last hours and the error type points to a contract change.
   2. Enable the feature flag `acme.kafka.executions.skip-offsets` with `partition:offset` (if
      present), or deploy the bounded error handler hotfix so the record goes to
      `executions.v1.order-service.dlt`.
   3. Last resort, with a second engineer reviewing: stop the consumer group and move the
      committed offset past the record with `kafka-consumer-groups --reset-offsets --to-offset <offset+1>`
      for that single partition. Write down the skipped offset: it must be replayed.
4. Verify recovery: lag on the partition drains, `FillsProcessedLate` resolves, time-to-fill p99 normal.
5. Replay: after the fix, re-publish the dead-lettered / skipped record (runbook
   `dead-letter-replay`). Fill processing is idempotent on `fillId`, so replaying is safe.
6. Reconcile: compare orders in `ROUTED`/`PARTIALLY_FILLED` older than 10 minutes with
   execution-service's fill store for the incident window.

## B. Consumer too slow (all partitions, offsets moving)

1. Listener processing time p99 (row 3) up? Then look at dependencies (row 4):
   - Hikari `pending > 0` or acquire time up -> DB is the bottleneck: see `db-pool-exhaustion` runbook.
   - Outbound HTTP latency up -> a downstream call inside the listener. Check that service.
2. Traffic spike (market open, index rebalance day)? Lag that drains after the spike is expected;
   the ticket alert, not the page, should fire. Scale out ONLY up to the partition count:
   consumers beyond the number of partitions stay idle.
3. Recent deploy changed `max.poll.records`, concurrency or added a slow call? Roll back.

## C. Rebalance storm

Signals: CloudWatch lag metrics missing (group not STABLE), logs full of
"Revoking/Assigned partitions", listener `max.poll.interval.ms` exceeded messages.

1. A listener call taking longer than `max.poll.interval.ms` gets the consumer kicked out, which
   triggers a rebalance, which repeats. Find the slow record or dependency (B.1).
2. Pods restarting (OOM, liveness failures) also cause rebalances: check pod restarts.
3. Mitigation: roll back, or temporarily reduce `max.poll.records` so a poll batch finishes in time.

## Escalate when

- Mitigation not effective within 30 minutes during market hours -> incident commander + product
  owner (customer comms), and execution-service on-call if the producer is involved.
- Any suspicion that fills were LOST (not just late) -> severity 1, involve operations for
  reconciliation with the venue/broker statements.

## Do not

- Do not restart all pods "to see if it helps": a poison message comes back after every restart,
  and the restarts add rebalances on top.
- Do not delete or recreate the consumer group: offsets would reset to the `auto.offset.reset` policy.
- Do not skip offsets without writing them down and replaying them later.
