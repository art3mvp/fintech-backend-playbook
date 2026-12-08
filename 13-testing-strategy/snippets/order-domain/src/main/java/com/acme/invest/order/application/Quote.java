package com.acme.invest.order.application;

import com.acme.invest.order.domain.Money;

import java.time.Instant;

public record Quote(String isin, Money bid, Money ask, Instant asOf) {}
