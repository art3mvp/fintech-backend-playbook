package com.acme.invest.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

import java.time.Duration;

/**
 * Topic definitions. In production topics are usually owned by infrastructure-as-code
 * (Terraform / a GitOps topic operator) with auto.create.topics.enable=false on the brokers;
 * declaring them here is still useful for local runs and as executable documentation.
 *
 * <p>Partition counts are a decision, not a default: they cap consumer parallelism and can only
 * be increased later, and increasing them remaps keys (hash(key) % partitions), which breaks
 * per-key ordering for in-flight data.
 */
@Configuration
public class KafkaTopicsConfig {

    private static final int RF = 3;                  // survive one broker loss with min.insync=2
    private static final String MIN_ISR = "2";

    /** Order lifecycle events. Key = accountId so all events of an account are ordered. */
    @Bean
    NewTopic ordersTopic() {
        return TopicBuilder.name("orders.v1")
                .partitions(24)
                .replicas(RF)
                .config(TopicConfig.MIN_IN_SYNC_REPLICAS_CONFIG, MIN_ISR)
                .config(TopicConfig.RETENTION_MS_CONFIG, String.valueOf(Duration.ofDays(14).toMillis()))
                .build();
    }

    /** Fills. Same key and partition count as orders.v1 so the two topics are co-partitioned. */
    @Bean
    NewTopic executionsTopic() {
        return TopicBuilder.name("executions.v1")
                .partitions(24)
                .replicas(RF)
                .config(TopicConfig.MIN_IN_SYNC_REPLICAS_CONFIG, MIN_ISR)
                .config(TopicConfig.RETENTION_MS_CONFIG, String.valueOf(Duration.ofDays(14).toMillis()))
                .build();
    }

    /**
     * Latest position per (accountId|isin). Compacted: Kafka keeps at least the last value per key,
     * so a new consumer can rebuild the full current state by reading from the beginning.
     * A null value (tombstone) deletes the key after delete.retention.ms.
     */
    @Bean
    NewTopic positionsTopic() {
        return TopicBuilder.name("positions.v1")
                .partitions(24)
                .replicas(RF)
                .compact()
                .config(TopicConfig.MIN_IN_SYNC_REPLICAS_CONFIG, MIN_ISR)
                .config(TopicConfig.MIN_COMPACTION_LAG_MS_CONFIG, String.valueOf(Duration.ofHours(1).toMillis()))
                .config(TopicConfig.DELETE_RETENTION_MS_CONFIG, String.valueOf(Duration.ofDays(1).toMillis()))
                .build();
    }

    /**
     * Quotes / FX ticks. High volume, only the recent past matters -> short time retention.
     * Key = isin (or currency pair). Losing a tick is tolerable, the next one supersedes it.
     */
    @Bean
    NewTopic pricesTopic() {
        return TopicBuilder.name("prices.v1")
                .partitions(48)
                .replicas(RF)
                .config(TopicConfig.MIN_IN_SYNC_REPLICAS_CONFIG, MIN_ISR)
                .config(TopicConfig.RETENTION_MS_CONFIG, String.valueOf(Duration.ofHours(6).toMillis()))
                .build();
    }

    /** Dead-letter topic for executions consumed by portfolio-service. Long retention: these need humans. */
    @Bean
    NewTopic executionsDlt() {
        return TopicBuilder.name("executions.v1.portfolio-service.dlt")
                .partitions(24)                       // same count: the recoverer keeps the partition
                .replicas(RF)
                .config(TopicConfig.MIN_IN_SYNC_REPLICAS_CONFIG, MIN_ISR)
                .config(TopicConfig.RETENTION_MS_CONFIG, String.valueOf(Duration.ofDays(30).toMillis()))
                .build();
    }
}
