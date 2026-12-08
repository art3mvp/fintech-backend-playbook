package com.acme.invest.order.adapter.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;

public interface OrderJpaRepository extends JpaRepository<OrderEntity, String> {

    List<OrderEntity> findByAccountIdAndStatusInOrderByCreatedAtDesc(String accountId, Collection<String> statuses);

    @Query("select coalesce(sum(o.quantity - o.filledQuantity), 0) from OrderEntity o "
            + "where o.accountId = :accountId and o.isin = :isin and o.side = 'SELL' "
            + "and o.status in ('NEW', 'VALIDATED', 'ROUTED', 'PARTIALLY_FILLED')")
    java.math.BigDecimal openSellQuantity(String accountId, String isin);
}
