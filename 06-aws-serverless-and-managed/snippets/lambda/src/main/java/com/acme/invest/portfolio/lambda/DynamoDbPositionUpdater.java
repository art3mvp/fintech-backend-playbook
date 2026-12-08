package com.acme.invest.portfolio.lambda;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.Update;

/**
 * Applies a fill to position + cash in ONE DynamoDB transaction, guarded by a conditional "fill marker" item.
 *
 * Why a database-level guard on top of Powertools idempotency? Powertools writes an INPROGRESS record,
 * runs the method, then marks it COMPLETED. If the function dies between our write and that COMPLETED
 * update, the INPROGRESS record eventually expires and a retry would run the side effect again.
 * For money and positions we want the effect itself to be at-most-once, so the marker lives in the
 * same transaction as the balance changes: either all three items are written or none.
 *
 * Single-table layout (table name from env):
 *   pk = ACCOUNT#{accountId}, sk = POSITION#{isin}       -> quantity (N), currency (S)
 *   pk = ACCOUNT#{accountId}, sk = CASH#{currency}       -> amount (N)
 *   pk = FILL#{fillId},       sk = FILL                  -> marker with TTL
 */
public final class DynamoDbPositionUpdater implements PositionUpdater {

    private static final Duration MARKER_TTL = Duration.ofDays(35); // longer than any redrive/replay window we allow

    private final DynamoDbClient dynamo;
    private final String tableName;
    private final Clock clock;

    public DynamoDbPositionUpdater(DynamoDbClient dynamo, String tableName, Clock clock) {
        this.dynamo = dynamo;
        this.tableName = tableName;
        this.clock = clock;
    }

    @Override
    public ApplyResult apply(FillExecuted fill) {
        var accountPk = s("ACCOUNT#" + fill.accountId());
        var ccy = fill.price().currency();

        // Cash moves the opposite way to the position: a BUY spends cash. Scale to the currency's minor units.
        BigDecimal notional = fill.quantity()
                .multiply(fill.price().amount())
                .setScale(ccy.getDefaultFractionDigits(), RoundingMode.HALF_EVEN);
        BigDecimal cashDelta = fill.side() == FillExecuted.Side.BUY ? notional.negate() : notional;

        var marker = TransactWriteItem.builder().put(Put.builder()
                .tableName(tableName)
                .item(Map.of(
                        "pk", s("FILL#" + fill.fillId()),
                        "sk", s("FILL"),
                        "orderId", s(fill.orderId()),
                        "expiresAt", n(String.valueOf(clock.instant().plus(MARKER_TTL).getEpochSecond()))))
                .conditionExpression("attribute_not_exists(pk)") // the actual exactly-once-in-effect guard
                .build()).build();

        var position = TransactWriteItem.builder().update(Update.builder()
                .tableName(tableName)
                .key(Map.of("pk", accountPk, "sk", s("POSITION#" + fill.isin())))
                // ADD on a number is atomic and creates the attribute if missing
                .updateExpression("ADD quantity :q SET updatedAt = :now, lastFillId = :fid")
                .expressionAttributeValues(Map.of(
                        ":q", n(fill.signedQuantity().toPlainString()),
                        ":now", s(clock.instant().toString()),
                        ":fid", s(fill.fillId())))
                .build()).build();

        var cash = TransactWriteItem.builder().update(Update.builder()
                .tableName(tableName)
                .key(Map.of("pk", accountPk, "sk", s("CASH#" + ccy.getCurrencyCode())))
                .updateExpression("ADD amount :delta SET updatedAt = :now")
                .expressionAttributeValues(Map.of(
                        ":delta", n(cashDelta.toPlainString()), // DynamoDB numbers are decimal strings: no double anywhere
                        ":now", s(clock.instant().toString())))
                .build()).build();

        try {
            dynamo.transactWriteItems(TransactWriteItemsRequest.builder()
                    .transactItems(marker, position, cash)
                    .clientRequestToken(fill.fillId()) // makes SDK retries of this exact call idempotent too
                    .build());
            return new ApplyResult(fill.fillId(), fill.accountId(), fill.isin(), fill.signedQuantity(), false);
        } catch (TransactionCanceledException e) {
            // Reasons are positional: index 0 is the marker Put. ConditionalCheckFailed there = already applied.
            var reasons = e.cancellationReasons();
            if (!reasons.isEmpty() && "ConditionalCheckFailed".equals(reasons.get(0).code())) {
                return new ApplyResult(fill.fillId(), fill.accountId(), fill.isin(), BigDecimal.ZERO, true);
            }
            throw e; // throttling / transaction conflict: let the message be retried
        }
    }

    private static AttributeValue s(String v) {
        return AttributeValue.fromS(v);
    }

    private static AttributeValue n(String v) {
        return AttributeValue.fromN(v);
    }
}
