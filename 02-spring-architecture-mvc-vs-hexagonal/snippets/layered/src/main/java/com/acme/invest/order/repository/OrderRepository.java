package com.acme.invest.order.repository;

import com.acme.invest.order.entity.OrderEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

/** Spring Data repository used directly by the service: zero boilerplate, but the service now
 *  depends on JPA types (entities, Pageable, derived-query naming). */
public interface OrderRepository extends JpaRepository<OrderEntity, UUID> {

    List<OrderEntity> findByAccountIdAndStatusIn(String accountId, List<OrderEntity.OrderStatus> statuses);
}
