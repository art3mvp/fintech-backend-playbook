package com.acme.invest.order.patterns.observer;

import com.acme.invest.order.domain.event.OrderPlaced;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * OBSERVER via Spring's ApplicationEventPublisher: the publisher does not know its observers.
 * The phase matters more than the pattern:
 *
 *  - @EventListener: runs synchronously, INSIDE the publisher's transaction. An exception here
 *    rolls back the order. Use for things that must be atomic with the order.
 *  - @TransactionalEventListener(AFTER_COMMIT): runs only if the commit succeeded. Its own
 *    exceptions cannot undo the order. Writing to the DB here needs a NEW transaction
 *    (REQUIRES_NEW), because the original one is already committed.
 *  - @Async + AFTER_COMMIT: does not block the HTTP response; needs @EnableAsync and a bounded
 *    executor. Lost if the JVM dies (in-memory only).
 *
 * Spring Modulith's @ApplicationModuleListener = @Async + @Transactional(REQUIRES_NEW) +
 * @TransactionalEventListener, and its Event Publication Registry persists the publication so
 * that it can be retried after a crash (closing the "lost in memory" gap).
 */
@Component
class OrderPlacedListeners {

    @EventListener
    void auditInSameTransaction(OrderPlaced event) {
        // e.g. insert an audit row; failure here rolls back the order (intended)
    }

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void notifyCustomerAfterCommit(OrderPlaced event) {
        // e.g. call notification-service; failure here must NOT affect the placed order
    }
}
