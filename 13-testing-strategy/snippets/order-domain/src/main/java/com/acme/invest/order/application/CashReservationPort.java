package com.acme.invest.order.application;

import com.acme.invest.order.domain.Money;

/** Port to portfolio-service. */
public interface CashReservationPort {
    /** @return true if the funds were reserved, false if the available balance was insufficient. */
    boolean reserve(String accountId, String orderId, Money amount);
}
