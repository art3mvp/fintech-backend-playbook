package com.acme.invest.order.saga;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface PlaceOrderSagaRepository extends JpaRepository<PlaceOrderSagaState, UUID> {
}
