package com.acme.invest.order.outbox;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.actuate.health.Status;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;

/**
 * Health contributor "outbox" (bean name minus the HealthIndicator suffix).
 *
 * Where it is wired (see application.yml):
 *  - NOT in the liveness group: restarting the pod does not fix a stuck relay or a slow broker,
 *    and if all pods fail liveness together Kubernetes restarts the whole fleet at once.
 *  - NOT in the readiness group: the backlog is shared by every instance; taking all pods out of
 *    the load balancer would turn "fills are late" into "nobody can place orders".
 *  - IN a "dependencies" group exposed on the management port, used by dashboards, synthetic
 *    checks and humans during triage.
 *
 * It never queries the database: it reads the snapshot refreshed by {@link OutboxMonitor}, so a
 * slow DB cannot make the health endpoint itself time out.
 *
 * Spring Boot 4 note: the health API moved to org.springframework.boot.health.contributor.*
 * (check the migration guide for your exact version).
 */
@Component
public class OutboxHealthIndicator implements HealthIndicator {

    /** Custom status; must be declared in management.endpoint.health.status.order. */
    static final Status DEGRADED = new Status("DEGRADED", "Outbox relay is lagging");

    private final OutboxMonitor monitor;
    private final Clock clock;
    private final Duration degradedAfter;
    private final Duration downAfter;
    private final Duration staleSnapshotAfter;

    public OutboxHealthIndicator(OutboxMonitor monitor,
                                 Clock clock,
                                 @Value("${acme.outbox.health.degraded-after:PT30S}") Duration degradedAfter,
                                 @Value("${acme.outbox.health.down-after:PT5M}") Duration downAfter) {
        this.monitor = monitor;
        this.clock = clock;
        this.degradedAfter = degradedAfter;
        this.downAfter = downAfter;
        this.staleSnapshotAfter = Duration.ofMinutes(1);
    }

    @Override
    public Health health() {
        var snapshot = monitor.latest();
        var snapshotAge = Duration.between(snapshot.takenAt(), clock.instant());

        // A monitor that stopped refreshing must not keep reporting the last good value.
        if (snapshotAge.compareTo(staleSnapshotAfter) > 0) {
            return Health.unknown()
                    .withDetail("reason", "outbox snapshot is stale")
                    .withDetail("snapshotAgeSeconds", snapshotAge.toSeconds())
                    .build();
        }

        Health.Builder builder;
        if (snapshot.oldestAge().compareTo(downAfter) > 0) {
            builder = Health.down();
        } else if (snapshot.oldestAge().compareTo(degradedAfter) > 0) {
            builder = Health.status(DEGRADED);
        } else {
            builder = Health.up();
        }
        // Details are aggregate numbers only: no event payloads, no account or order ids.
        return builder
                .withDetail("pending", snapshot.pending())
                .withDetail("oldestAgeSeconds", snapshot.oldestAge().toSeconds())
                .build();
    }
}
