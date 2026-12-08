package com.acme.invest.order.app;

import com.acme.invest.order.config.OrderServiceProperties;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

/**
 * @Scheduled runs on EVERY instance. With 4 pods this job would run 4 times concurrently.
 * ShedLock stores a lock row in the shared DB: only the instance that wins the row runs it.
 *  - lockAtMostFor: safety net if the node dies mid-run; must be well above the normal run time.
 *  - lockAtLeastFor: keeps the lock briefly so a fast run on one node is not repeated by another
 *    node whose clock fires a few ms later.
 * ShedLock is NOT a scheduler and not leader election: it just skips the run when the lock is taken.
 *
 * The job itself is not @Transactional; it calls the transactional method on OrderWriter so the
 * lock and the business transaction stay separate.
 */
@Component
public class ExpireStaleOrdersJob {

    private static final Logger log = LoggerFactory.getLogger(ExpireStaleOrdersJob.class);

    private final OrderWriter writer;
    private final OrderServiceProperties props;
    private final Clock clock;

    public ExpireStaleOrdersJob(OrderWriter writer, OrderServiceProperties props, Clock clock) {
        this.writer = writer;
        this.props = props;
        this.clock = clock;
    }

    @Scheduled(cron = "${acme.orders.expiry-cron}", zone = "UTC")
    @SchedulerLock(name = "expireStaleLimitOrders", lockAtMostFor = "PT4M", lockAtLeastFor = "PT30S")
    public void expireStaleLimitOrders() {
        var cutoff = clock.instant().minus(props.limitOrderTtl());
        int expired = writer.expireLimitOrdersCreatedBefore(cutoff);
        log.info("Expired {} stale LIMIT orders created before {}", expired, cutoff);
    }
}
