package com.acme.invest.order.persistence;

import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbIndex;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.model.BatchWriteResult;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryConditional;
import software.amazon.awssdk.enhanced.dynamodb.model.WriteBatch;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Position access patterns using the record-based mapping (PositionItem).
 */
public class PositionRepository {

    private static final int BATCH_WRITE_MAX_ITEMS = 25;   // BatchWriteItem limit per call
    private static final int MAX_BATCH_ATTEMPTS = 8;

    private final DynamoDbEnhancedClient enhanced;
    private final DynamoDbTable<PositionItem> table;
    private final DynamoDbIndex<PositionItem> byInstrument; // GSI1, entity "POSITION": INSTR#isin / ACCT#a

    public PositionRepository(DynamoDbEnhancedClient enhanced, DynamoDbTable<PositionItem> table) {
        this.enhanced = enhanced;
        this.table = table;
        this.byInstrument = table.index(Keys.GSI1);
    }

    /** AP: one position. GetItem on the full primary key. */
    public Optional<PositionItem> find(String accountId, String isin) {
        return Optional.ofNullable(table.getItem(Key.builder()
                .partitionValue(Keys.accountPk(accountId))
                .sortValue(Keys.positionSk(isin))
                .build()));
    }

    /**
     * AP: all positions of an account. Query PK = ACCT#a AND begins_with(SK, "POS#").
     * The key condition narrows the read to position items only, so the PROFILE and CASH items in the
     * same item collection are never read or billed. (A filter expression would read and bill them.)
     * PageIterable.items() transparently follows LastEvaluatedKey across 1 MB pages.
     */
    public List<PositionItem> findByAccount(String accountId) {
        var condition = QueryConditional.sortBeginsWith(Key.builder()
                .partitionValue(Keys.accountPk(accountId))
                .sortValue(Keys.POSITION_PREFIX)
                .build());
        return table.query(r -> r.queryConditional(condition)).items().stream().toList();
    }

    /**
     * AP: who holds an instrument (corporate actions: dividends, splits). GSI1 is overloaded: the same
     * index also holds account timelines (ACCT#a / ORDER#...), so we constrain the sort key prefix to
     * make sure only position items are mapped into PositionItem.
     */
    public List<PositionItem> holdersOf(String isin) {
        var condition = QueryConditional.sortBeginsWith(Key.builder()
                .partitionValue(Keys.instrumentPk(isin))
                .sortValue("ACCT#")
                .build());
        return byInstrument.query(r -> r.queryConditional(condition)).stream()
                .flatMap(page -> page.items().stream())
                .toList();
    }

    /**
     * Backfill / migration load (e.g. rebuilding the projection from portfolio-service).
     * BatchWriteItem is NOT atomic and NOT conditional: each put is independent, and the call can
     * succeed while returning some items as "unprocessed" (typically throttling). Ignoring them
     * silently loses data, so retry them with exponential backoff and jitter.
     * A plain loop here (not a Stream) because of the stateful retry with sleeps.
     */
    public void backfill(List<PositionItem> positions) throws InterruptedException {
        for (int from = 0; from < positions.size(); from += BATCH_WRITE_MAX_ITEMS) {
            List<PositionItem> pending = new ArrayList<>(
                    positions.subList(from, Math.min(from + BATCH_WRITE_MAX_ITEMS, positions.size())));
            for (int attempt = 1; !pending.isEmpty(); attempt++) {
                if (attempt > MAX_BATCH_ATTEMPTS) {
                    throw new IllegalStateException(pending.size() + " items still unprocessed after retries");
                }
                var batch = WriteBatch.builder(PositionItem.class).mappedTableResource(table);
                pending.forEach(batch::addPutItem);
                BatchWriteResult result = enhanced.batchWriteItem(r -> r.addWriteBatch(batch.build()));
                pending = new ArrayList<>(result.unprocessedPutItemsForTable(table));
                if (!pending.isEmpty()) {
                    Thread.sleep(backoffMillis(attempt));
                }
            }
        }
    }

    private static long backoffMillis(int attempt) {
        long cap = Math.min(5_000, 50L * (1L << attempt));
        return ThreadLocalRandom.current().nextLong(cap / 2, cap + 1); // "equal jitter"
    }
}
