package com.acme.invest.order.testsupport;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

/** Real broker (KRaft, no ZooKeeper). Separate from Postgres so slices only start what they need. */
@TestConfiguration(proxyBeanMethods = false)
public class KafkaContainerConfig {

    @Bean
    @ServiceConnection
    KafkaContainer kafka() {
        // apache/kafka-native starts in well under a second-scale budget compared with the JVM image;
        // pin the version your cluster runs.
        return new KafkaContainer(DockerImageName.parse("apache/kafka-native:3.8.0")).withReuse(true);
    }
}
