package com.acme.invest.portfolio;

import com.acme.invest.order.OrderPlaced;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * Cross-module integration by EVENT, not by calling order internals.
 * @ApplicationModuleListener = @Async + @Transactional(REQUIRES_NEW) + @TransactionalEventListener.
 * With a spring-modulith-starter-jpa/jdbc on the classpath, the Event Publication Registry stores
 * the publication in the order's transaction and marks it complete when this listener succeeds,
 * so incomplete ones can be resubmitted after a crash.
 *
 * Note portfolio depends on order's API type OrderPlaced; order does not depend on portfolio.
 */
@Component
class OrderPlacedHandler {

    @ApplicationModuleListener
    void on(OrderPlaced event) {
        // reserve cash for BUY / units for SELL in portfolio's own tables
    }
}
