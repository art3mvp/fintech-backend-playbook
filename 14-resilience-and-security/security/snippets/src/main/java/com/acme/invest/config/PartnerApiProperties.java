package com.acme.invest.config;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Credentials for an external market-data partner, loaded from AWS Secrets Manager at startup
 * (see application-security.yml: spring.config.import=aws-secretsmanager:...). Enable with
 * @EnableConfigurationProperties(PartnerApiProperties.class) or @ConfigurationPropertiesScan.
 *
 * Rules applied:
 *  - The secret is never in Git, in the image, in a plain env var in the task definition, or in a log line.
 *  - Fail fast: @Validated + @NotBlank make the app refuse to start without it, instead of failing on first use.
 *  - toString() is overridden: records print every component by default, so one log.info("{}", props) or an
 *    exception message would leak the key.
 *  - Rotation: Secrets Manager rotates on a schedule; with two valid keys at the partner (current + previous)
 *    the app can pick up the new value on restart or via the starter's reload support without an outage.
 */
@Validated
@ConfigurationProperties(prefix = "acme.partners.market-data")
public record PartnerApiProperties(@NotBlank String baseUrl, @NotBlank String apiKey) {

    @Override
    public String toString() {
        return "PartnerApiProperties[baseUrl=" + baseUrl + ", apiKey=***]";
    }
}
