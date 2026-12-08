package com.acme.invest.order.contract;

import au.com.dius.pact.consumer.MessagePactBuilder;
import au.com.dius.pact.consumer.dsl.PactDslJsonBody;
import au.com.dius.pact.consumer.junit5.PactConsumerTestExt;
import au.com.dius.pact.consumer.junit5.PactTestFor;
import au.com.dius.pact.consumer.junit5.ProviderType;
import au.com.dius.pact.core.model.PactSpecVersion;
import au.com.dius.pact.core.model.V4Interaction;
import au.com.dius.pact.core.model.V4Pact;
import au.com.dius.pact.core.model.annotations.Pact;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Contract for an EVENT (executions.v1, produced by execution-service). There is no HTTP call:
 * the consumer states which message shape it can handle, the test feeds that message to the same
 * deserialization the listener uses, and the provider later verifies that the messages it really
 * publishes match. Complements, does not replace, Schema Registry compatibility checks: the
 * registry checks the schema evolves compatibly, the pact checks that what consumers rely on is
 * actually produced.
 */
@ExtendWith(PactConsumerTestExt.class)
@PactTestFor(providerName = "execution-service", providerType = ProviderType.ASYNCH, pactVersion = PactSpecVersion.V4)
class ExecutionEventsPactTest {

    private static final String DECIMAL = "\\d+(\\.\\d+)?";

    /** Mirrors the record consumed by ExecutionEventListener. */
    record ExecutionEvent(String executionId, String orderId, BigDecimal quantity, BigDecimal price, String currency,
                          Instant executedAt) {}

    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @Pact(consumer = "order-service")
    V4Pact partialFill(MessagePactBuilder builder) {
        var body = new PactDslJsonBody()
                .stringType("executionId", "exec-1")
                .stringType("orderId", "ord-1")
                .stringMatcher("quantity", DECIMAL, "3")
                .stringMatcher("price", DECIMAL, "149.95")
                .stringMatcher("currency", "[A-Z]{3}", "USD")
                .stringMatcher("executedAt", "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?Z", "2026-03-02T09:30:01Z");

        return builder
                .given("order ord-1 is routed")
                .expectsToReceive("a partial fill on executions.v1")
                .withMetadata(Map.of("contentType", "application/json"))
                .withContent(body)
                .toPact(V4Pact.class);
    }

    @Test
    @PactTestFor(pactMethod = "partialFill")
    void order_service_can_read_a_fill(V4Interaction.AsynchronousMessage message) throws Exception {
        var payload = message.getContents().getContents().valueAsString();

        var event = mapper.readValue(payload, ExecutionEvent.class); // same mapper config as the listener

        assertThat(event.quantity()).isEqualByComparingTo("3");
        assertThat(event.price()).isEqualByComparingTo("149.95");
        assertThat(event.executedAt()).isEqualTo(Instant.parse("2026-03-02T09:30:01Z"));
    }
}
