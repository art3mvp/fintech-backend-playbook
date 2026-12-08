package com.acme.invest.order.persistence;

import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbAttribute;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbImmutable;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbPartitionKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSecondaryPartitionKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSecondarySortKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSortKey;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Position projection as a Java record, mapped with @DynamoDbImmutable.
 *
 * How this works with the Enhanced Client (TableSchema.fromImmutableClass):
 *  - every non-static, non-Object method is treated as an attribute getter -> record accessors fit;
 *    do NOT add extra instance methods here (or mark them @DynamoDbIgnore), they would be mapped too;
 *  - a builder whose setter names match the getter names (pk(..), sk(..), ...) and a build() method;
 *  - a public static builder() lets the mapper create builders without reflection on a constructor.
 *  - annotations on record components propagate to the generated accessor methods
 *    (the mapper annotations target METHOD), which is where the introspector reads them.
 *
 * Item: PK=ACCT#accountId, SK=POS#isin; GSI1: INSTR#isin / ACCT#accountId ("who holds this ISIN",
 * used for corporate actions). quantity/costBasis are maintained with atomic ADD in FillWriter.
 * availableQuantity = quantity minus what open SELL orders have reserved. It is stored, not derived,
 * because condition expressions cannot do arithmetic ("quantity - reserved >= :q" is not allowed),
 * so the value we must compare against has to exist as an attribute.
 */
@DynamoDbImmutable(builder = PositionItem.Builder.class)
public record PositionItem(
        @DynamoDbPartitionKey @DynamoDbAttribute("PK") String pk,
        @DynamoDbSortKey @DynamoDbAttribute("SK") String sk,
        @DynamoDbSecondaryPartitionKey(indexNames = Keys.GSI1) @DynamoDbAttribute("GSI1PK") String gsi1pk,
        @DynamoDbSecondarySortKey(indexNames = Keys.GSI1) @DynamoDbAttribute("GSI1SK") String gsi1sk,
        String entityType,
        String accountId,
        String isin,
        BigDecimal quantity,
        BigDecimal availableQuantity,
        BigDecimal costBasis,
        String currency,
        Instant updatedAt) {

    public static PositionItem of(String accountId, String isin, BigDecimal quantity,
                                  BigDecimal costBasis, String currency, Instant now) {
        return builder()
                .pk(Keys.accountPk(accountId))
                .sk(Keys.positionSk(isin))
                .gsi1pk(Keys.instrumentPk(isin))
                .gsi1sk(Keys.accountPk(accountId))
                .entityType("POSITION")
                .accountId(accountId)
                .isin(isin)
                .quantity(quantity)
                .availableQuantity(quantity)
                .costBasis(costBasis)
                .currency(currency)
                .updatedAt(now)
                .build();
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private String pk;
        private String sk;
        private String gsi1pk;
        private String gsi1sk;
        private String entityType;
        private String accountId;
        private String isin;
        private BigDecimal quantity;
        private BigDecimal availableQuantity;
        private BigDecimal costBasis;
        private String currency;
        private Instant updatedAt;

        public Builder pk(String v) { this.pk = v; return this; }
        public Builder sk(String v) { this.sk = v; return this; }
        public Builder gsi1pk(String v) { this.gsi1pk = v; return this; }
        public Builder gsi1sk(String v) { this.gsi1sk = v; return this; }
        public Builder entityType(String v) { this.entityType = v; return this; }
        public Builder accountId(String v) { this.accountId = v; return this; }
        public Builder isin(String v) { this.isin = v; return this; }
        public Builder quantity(BigDecimal v) { this.quantity = v; return this; }
        public Builder availableQuantity(BigDecimal v) { this.availableQuantity = v; return this; }
        public Builder costBasis(BigDecimal v) { this.costBasis = v; return this; }
        public Builder currency(String v) { this.currency = v; return this; }
        public Builder updatedAt(Instant v) { this.updatedAt = v; return this; }

        public PositionItem build() {
            return new PositionItem(pk, sk, gsi1pk, gsi1sk, entityType, accountId, isin,
                    quantity, availableQuantity, costBasis, currency, updatedAt);
        }
    }
}
