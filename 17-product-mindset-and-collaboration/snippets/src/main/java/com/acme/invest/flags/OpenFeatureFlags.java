package com.acme.invest.flags;

import dev.openfeature.sdk.Client;
import dev.openfeature.sdk.EvaluationContext;
import dev.openfeature.sdk.ImmutableContext;
import dev.openfeature.sdk.Value;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Adapter from our {@link FeatureFlags} port to the vendor-neutral OpenFeature SDK. The concrete
 * provider (a commercial flag service, an open-source flag server, or an in-memory provider in
 * tests) is registered once at startup on {@code OpenFeatureAPI}; see snippets/README.md.
 */
@Component
public class OpenFeatureFlags implements FeatureFlags {

    private static final Logger log = LoggerFactory.getLogger(OpenFeatureFlags.class);

    private final Client client;

    public OpenFeatureFlags(Client client) { // constructor injection; Client bean built in config
        this.client = client;
    }

    @Override
    public boolean isEnabled(FlagKey flag, FlagContext context) {
        EvaluationContext evaluationContext = new ImmutableContext(
                context.accountId(), // targeting key: makes "5% of accounts" stable per account
                Map.of("country", new Value(context.countryCode()),
                       "staff", new Value(context.staff())));
        try {
            // OpenFeature itself returns the default on provider errors; the catch is a second
            // line of defence so a misbehaving provider can never break order placement.
            return client.getBooleanValue(flag.key(), false, evaluationContext);
        } catch (RuntimeException e) {
            log.warn("Flag evaluation failed for {}, using safe default false", flag.key(), e);
            return false;
        }
    }
}
