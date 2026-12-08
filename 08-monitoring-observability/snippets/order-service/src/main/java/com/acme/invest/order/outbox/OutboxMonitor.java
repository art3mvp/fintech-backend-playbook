package com.acme.invest.order.outbox;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Measures the transactional-outbox backlog of order-service.
 *
 * Two numbers matter:
 *  - pending count: how much is queued;
 *  - age of the oldest unpublished event: how LATE downstream consumers are. This is the one to
 *    alert on. 5,000 pending events at market open may be fine if they are 300 ms old; 3 pending
 *    events that are 10 minutes old mean the relay is stuck.
 *
 * Why a scheduled refresh instead of a Gauge that queries the DB directly:
 *  - a gauge function runs on every scrape, from every scraper (Prometheus HA pairs, an agent,
 *    someone hitting /actuator/prometheus by hand), and would hammer the database;
 *  - the HealthIndicator reads the same snapshot, so health checks never hit the DB either.
 *
 * Requires @EnableScheduling somewhere in the application.
 */
@Component
public class OutboxMonitor {

    public record Snapshot(long pending, Duration oldestAge, Instant takenAt) {
        static Snapshot empty(Instant now) {
            return new Snapshot(0, Duration.ZERO, now);
        }
    }

    private final JdbcClient jdbc;
    private final Clock clock;
    // Gauges keep only a WEAK reference to the observed object. Holding it in a field of this
    // singleton keeps it strongly reachable; otherwise the gauge silently starts reporting NaN.
    private final AtomicReference<Snapshot> latest;

    public OutboxMonitor(JdbcClient jdbc, MeterRegistry registry, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.latest = new AtomicReference<>(Snapshot.empty(clock.instant()));

        Gauge.builder("acme.outbox.pending", latest, ref -> ref.get().pending())
                .description("Unpublished outbox events")
                .register(registry);

        Gauge.builder("acme.outbox.oldest.age", latest, ref -> ref.get().oldestAge().toMillis() / 1000.0)
                .description("Age of the oldest unpublished outbox event")
                .baseUnit("seconds")
                .register(registry);
    }

    @Scheduled(fixedDelayString = "${acme.outbox.monitor-interval:PT10S}")
    void refresh() {
        Instant now = clock.instant();
        // Hits a partial index on (created_at) WHERE published_at IS NULL, so it stays cheap
        // even when the outbox table holds millions of already-published rows.
        Snapshot snapshot = jdbc.sql("""
                        SELECT count(*) AS pending, min(created_at) AS oldest
                        FROM outbox_event
                        WHERE published_at IS NULL
                        """)
                .query((rs, rowNum) -> {
                    long pending = rs.getLong("pending");
                    Timestamp oldest = rs.getTimestamp("oldest");
                    Duration age = oldest == null ? Duration.ZERO : Duration.between(oldest.toInstant(), now);
                    return new Snapshot(pending, age, now);
                })
                .single();
        latest.set(snapshot);
    }

    public Snapshot latest() {
        return latest.get();
    }
}
