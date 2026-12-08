package com.acme.invest.order.persistence;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.zip.CRC32;

/**
 * Single place that knows the key grammar of the "acme-trading" table.
 * Every PK/SK/GSI key is built here so nobody concatenates strings by hand in a repository.
 *
 * Base table                    GSI1 (overloaded)              GSI2 (sparse)        GSI3 (sparse, sharded)
 * ACCT#a   PROFILE
 * ACCT#a   CASH#EUR
 * ACCT#a   POS#isin             INSTR#isin  ACCT#a
 * ORDER#o  ORDER                ACCT#a  ORDER#ts#o             ACCT#a  OPEN#ts#o    OPEN#day#shard  o
 * ORDER#o  TRADE#ts#t           ACCT#a  TRADE#ts#t
 * IDEMP#a#key  IDEMP
 */
public final class Keys {

    public static final String TABLE = "acme-trading";
    public static final String GSI1 = "GSI1";          // account timelines + instrument holders
    public static final String GSI2 = "GSI2";          // open orders per account (sparse)
    public static final String GSI3 = "GSI3";          // open orders per trading day, write-sharded (sparse)
    public static final int OPEN_ORDER_SHARDS = 16;

    /**
     * Fixed-width UTC timestamp. Instant.toString() is NOT safe in sort keys: it drops trailing zero
     * fractions, so "...:30Z" sorts AFTER "...:30.120Z" even though it is earlier. Fixed width
     * (always 6 fraction digits) makes lexicographic order equal chronological order.
     */
    private static final DateTimeFormatter SORTABLE_TS =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSSSS'Z'").withZone(ZoneOffset.UTC);

    private Keys() {
    }

    public static String ts(Instant instant) {
        return SORTABLE_TS.format(instant.truncatedTo(ChronoUnit.MICROS));
    }

    // ---------- base table ----------

    public static String accountPk(String accountId) {
        return "ACCT#" + checkId(accountId);
    }

    public static final String PROFILE_SK = "PROFILE";

    public static String cashSk(String currency) {
        return "CASH#" + currency;
    }

    public static final String POSITION_PREFIX = "POS#";

    public static String positionSk(String isin) {
        return POSITION_PREFIX + checkId(isin);
    }

    public static String orderPk(String orderId) {
        return "ORDER#" + checkId(orderId);
    }

    public static final String ORDER_SK = "ORDER";
    public static final String TRADE_PREFIX = "TRADE#";

    public static String tradeSk(Instant executedAt, String tradeId) {
        return TRADE_PREFIX + ts(executedAt) + "#" + checkId(tradeId);
    }

    public static String idempotencyPk(String accountId, String idempotencyKey) {
        return "IDEMP#" + checkId(accountId) + "#" + checkId(idempotencyKey);
    }

    public static final String IDEMPOTENCY_SK = "IDEMP";

    // ---------- GSI1: overloaded ----------

    public static final String ORDER_PREFIX = "ORDER#";

    public static String orderTimelineSk(Instant createdAt, String orderId) {
        return ORDER_PREFIX + ts(createdAt) + "#" + orderId;
    }

    /** Inclusive lower bound for a BETWEEN on GSI1SK. */
    public static String orderTimelineFrom(Instant from) {
        return ORDER_PREFIX + ts(from);
    }

    /** Inclusive upper bound: '~' (0x7E) sorts after '#', digits, letters and '-' used in ids. */
    public static String orderTimelineTo(Instant to) {
        return ORDER_PREFIX + ts(to) + "~";
    }

    public static String tradeTimelineSk(Instant executedAt, String tradeId) {
        return TRADE_PREFIX + ts(executedAt) + "#" + tradeId;
    }

    public static String instrumentPk(String isin) {
        return "INSTR#" + checkId(isin);
    }

    // ---------- GSI2 / GSI3: sparse open-order indexes ----------

    public static String openOrderSk(Instant createdAt, String orderId) {
        return "OPEN#" + ts(createdAt) + "#" + orderId;
    }

    /**
     * Write sharding: all open orders of a day under ONE partition key would be a hot key
     * (every order placement and every fill writes to it). Spreading over N suffixes keeps each
     * GSI partition below the per-partition write ceiling; the end-of-day sweep queries N shards.
     * The shard is derived from the orderId (not random) so it can be recomputed on update.
     */
    public static String openOrderShardPk(LocalDate tradeDate, String orderId) {
        return "OPEN#" + tradeDate + "#" + shardOf(orderId);
    }

    public static String openOrderShardPk(LocalDate tradeDate, int shard) {
        return "OPEN#" + tradeDate + "#" + shard;
    }

    static int shardOf(String orderId) {
        var crc = new CRC32();  // stable across JVMs, unlike String.hashCode() it is not a language detail
        crc.update(orderId.getBytes(StandardCharsets.UTF_8));
        return (int) (crc.getValue() % OPEN_ORDER_SHARDS);
    }

    /**
     * TransactWriteItems ClientRequestToken (1..36 chars). It must identify ONE exact request: reusing a
     * token within its 10-minute window with different parameters fails with
     * IdempotentParameterMismatchException. So it includes the orderId: an SDK-level retry of the same
     * call reuses it, while a client retry that minted a new orderId gets a new token and is
     * deduplicated by the IDEMP item's condition instead.
     */
    public static String clientRequestToken(String accountId, String idempotencyKey, String orderId) {
        String raw = accountId + "|" + idempotencyKey + "|" + orderId;
        return UUID.nameUUIDFromBytes(raw.getBytes(StandardCharsets.UTF_8)).toString();
    }

    /** '#' is the delimiter of the key grammar, so it must never appear inside an id. */
    private static String checkId(String id) {
        if (id == null || id.isBlank() || id.indexOf('#') >= 0) {
            throw new IllegalArgumentException("invalid key component: " + id);
        }
        return id;
    }
}
