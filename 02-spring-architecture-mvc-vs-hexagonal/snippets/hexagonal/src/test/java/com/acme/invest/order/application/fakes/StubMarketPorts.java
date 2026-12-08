package com.acme.invest.order.application.fakes;

import com.acme.invest.order.application.port.out.BuyingPowerPort;
import com.acme.invest.order.application.port.out.ReferencePricePort;
import com.acme.invest.order.application.port.out.UnitOfWork;
import com.acme.invest.order.domain.model.AccountId;
import com.acme.invest.order.domain.model.BuyingPower;
import com.acme.invest.order.domain.model.Isin;
import com.acme.invest.order.domain.model.Money;
import com.acme.invest.order.domain.model.Quantity;
import com.acme.invest.order.domain.model.Side;

import java.util.Currency;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/** Configurable stubs for the read-only ports, plus a UnitOfWork that just runs the work. */
public final class StubMarketPorts {

    private StubMarketPorts() {
    }

    public static class StubBuyingPower implements BuyingPowerPort {
        private final Map<AccountId, BuyingPower> byAccount = new HashMap<>();

        public StubBuyingPower given(AccountId account, Money cash, Quantity sellable) {
            byAccount.put(account, new BuyingPower(cash, sellable));
            return this;
        }

        @Override
        public BuyingPower buyingPowerFor(AccountId accountId, Isin isin, Currency currency) {
            var bp = byAccount.get(accountId);
            if (bp == null) {
                throw new IllegalStateException("Test did not stub buying power for " + accountId);
            }
            return bp;
        }
    }

    public static class StubPrices implements ReferencePricePort {
        private final Map<Isin, Money> prices = new HashMap<>();

        public StubPrices given(Isin isin, Money price) {
            prices.put(isin, price);
            return this;
        }

        @Override
        public Money referencePrice(Isin isin, Side side) {
            return prices.get(isin);
        }
    }

    /** Runs the work inline; counts calls so a test can assert the transactional boundary was used. */
    public static class ImmediateUnitOfWork implements UnitOfWork {
        public int transactions;

        @Override
        public <T> T inTransaction(Supplier<T> work) {
            transactions++;
            return work.get();
        }
    }
}
