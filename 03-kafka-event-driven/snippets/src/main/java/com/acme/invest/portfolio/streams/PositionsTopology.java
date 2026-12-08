package com.acme.invest.portfolio.streams;

import com.acme.invest.common.events.EventEnvelope;
import com.acme.invest.execution.events.ExecutionReported;
import com.acme.invest.order.events.OrderEvent.Side;
import com.fasterxml.jackson.core.type.TypeReference;
import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.common.utils.Bytes;
import org.apache.kafka.streams.KeyValue;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.kstream.Consumed;
import org.apache.kafka.streams.kstream.Grouped;
import org.apache.kafka.streams.kstream.KStream;
import org.apache.kafka.streams.kstream.KTable;
import org.apache.kafka.streams.kstream.Materialized;
import org.apache.kafka.streams.kstream.Produced;
import org.apache.kafka.streams.kstream.Suppressed;
import org.apache.kafka.streams.kstream.TimeWindows;
import org.apache.kafka.streams.state.KeyValueStore;
import org.apache.kafka.streams.state.WindowStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafkaStreams;
import org.springframework.kafka.support.serializer.JsonSerde;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Duration;
import java.time.Instant;

/**
 * Kafka Streams alternative to the DB-backed projector: fold fills into positions.
 *
 * <pre>
 * executions.v1 (key=accountId)
 *   -> selectKey(accountId|isin)          [repartition topic: positions need a finer key]
 *   -> groupByKey -> aggregate             [RocksDB store "positions-store" + changelog topic]
 *   -> positions.v1 (compacted, key=accountId|isin)
 *
 * executions.v1 -> groupBy(isin) -> 1-minute tumbling windows -> traded volume per instrument
 * </pre>
 *
 * With processing.guarantee=exactly_once_v2 the read of a fill, the state-store update (changelog)
 * and the write to positions.v1 commit atomically: a crash never double-counts a fill. This holds
 * because input, state and output are ALL Kafka. Upstream duplicates (same fill re-published with
 * a new eventId) are still the producer's problem.
 */
@Configuration
@EnableKafkaStreams
public class PositionsTopology {

    /** Aggregated position. Average-cost method, amounts in the instrument currency. */
    public record PositionState(String accountId, String isin, BigDecimal quantity, BigDecimal costBasis,
                                String currency, String lastExecutionId, Instant updatedAt) {

        static PositionState empty() {
            return new PositionState(null, null, BigDecimal.ZERO, BigDecimal.ZERO, null, null, Instant.EPOCH);
        }

        PositionState apply(ExecutionReported fill) {
            BigDecimal newQty;
            BigDecimal newCost;
            if (fill.side() == Side.BUY) {
                newQty = quantity.add(fill.quantity());
                newCost = costBasis.add(fill.grossAmount().amount());
            } else {
                newQty = quantity.subtract(fill.quantity());
                // Remove the sold fraction of the cost basis. DECIMAL64 bounds the division precision.
                newCost = quantity.signum() == 0 ? BigDecimal.ZERO
                        : costBasis.subtract(costBasis.multiply(fill.quantity()).divide(quantity, MathContext.DECIMAL64));
            }
            return new PositionState(fill.accountId().toString(), fill.isin(), newQty, newCost,
                    fill.price().currency().getCurrencyCode(), fill.executionId(), fill.executedAt());
        }
    }

    @Bean
    KStream<String, EventEnvelope<ExecutionReported>> positionsPipeline(StreamsBuilder builder) {
        Serde<EventEnvelope<ExecutionReported>> fillSerde =
                new JsonSerde<EventEnvelope<ExecutionReported>>(new TypeReference<>() { }).noTypeInfo().ignoreTypeHeaders();
        Serde<PositionState> positionSerde = new JsonSerde<>(PositionState.class).noTypeInfo().ignoreTypeHeaders();
        Serde<BigDecimal> decimalSerde = new JsonSerde<>(BigDecimal.class).noTypeInfo().ignoreTypeHeaders();

        KStream<String, EventEnvelope<ExecutionReported>> fills =
                builder.stream("executions.v1", Consumed.with(Serdes.String(), fillSerde));

        // 1) Stateful aggregation: positions per (account, instrument).
        KTable<String, PositionState> positions = fills
                .selectKey((accountId, env) -> accountId + "|" + env.payload().isin())
                .groupByKey(Grouped.with("fills-by-position", Serdes.String(), fillSerde))
                .aggregate(PositionState::empty,
                        (key, env, current) -> current.apply(env.payload()),
                        Materialized.<String, PositionState, KeyValueStore<Bytes, byte[]>>as("positions-store")
                                .withKeySerde(Serdes.String())
                                .withValueSerde(positionSerde));

        // KTable -> changelog stream. A closed position (quantity 0) becomes a tombstone so the
        // compacted topic eventually forgets it.
        positions.toStream()
                .mapValues(p -> p.quantity().signum() == 0 ? null : p)
                .to("positions.v1", Produced.with(Serdes.String(), positionSerde));

        // 2) Windowing: traded volume per instrument in 1-minute tumbling windows (event time =
        //    record timestamp = executedAt, set by the producer). Late fills up to 30s are accepted.
        fills.groupBy((accountId, env) -> env.payload().isin(), Grouped.with("fills-by-isin", Serdes.String(), fillSerde))
                .windowedBy(TimeWindows.ofSizeAndGrace(Duration.ofMinutes(1), Duration.ofSeconds(30)))
                .aggregate(() -> BigDecimal.ZERO,
                        (isin, env, total) -> total.add(env.payload().quantity()),
                        Materialized.<String, BigDecimal, WindowStore<Bytes, byte[]>>as("volume-1m-store")
                                .withKeySerde(Serdes.String())
                                .withValueSerde(decimalSerde))
                // Emit ONE final result per window instead of an update per fill.
                .suppress(Suppressed.untilWindowCloses(Suppressed.BufferConfig.unbounded()))
                .toStream()
                .map((windowedIsin, volume) -> KeyValue.pair(
                        windowedIsin.key() + "@" + windowedIsin.window().startTime(), volume))
                .to("instrument-volume-1m.v1", Produced.with(Serdes.String(), decimalSerde));

        return fills;
    }
}
