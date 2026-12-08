package com.acme.invest.order.recurring;

/** Mapped to HTTP 404 by the web layer: for users outside the rollout the feature does not exist. */
public class FeatureNotEnabledException extends RuntimeException {
    public FeatureNotEnabledException(String feature) {
        super("Feature not enabled: " + feature);
    }
}
