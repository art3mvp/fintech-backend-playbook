# 07 - Testing event-driven code and contract testing events

[Back to README](README.md) | Code:
[`ExecutionListenerIT.java`](snippets/src/test/java/com/acme/invest/portfolio/ExecutionListenerIT.java)

---

## 1. Test pyramid for a Kafka service

| Level | What | Tooling | Speed |
|---|---|---|---|
| Unit | business logic without Kafka: `PositionState.apply`, saga transitions (`PlaceOrderSaga.handle` with fakes) | JUnit 5, AssertJ | ms |
| Topology | Kafka Streams logic without a broker | `TopologyTestDriver` | ms |
| Integration | listener + serializers + error handler + DB against **real** Kafka and PostgreSQL | Testcontainers (or EmbeddedKafka) | seconds |
| Contract | producer and consumer agree on the event shape and semantics | Schema Registry compatibility check, Pact/Spring Cloud Contract messaging | seconds, in CI |
| End-to-end | a few critical flows across services (place order -> position) in a test environment | synthetic orders, observability | minutes |

Keep the logic out of the listener method so most tests are plain unit tests. The listener should
be a thin adapter: deserialize, call a service, acknowledge.

## 2. EmbeddedKafka vs Testcontainers

| | `@EmbeddedKafka` (spring-kafka-test) | Testcontainers (`org.testcontainers.kafka.KafkaContainer`) |
|---|---|---|
| What runs | in-JVM broker started from Kafka's test kit | real broker image in Docker (e.g. `apache/kafka`) |
| Startup | fast, no Docker | a few seconds; Docker required (CI runners need it) |
| Fidelity | same broker code, but in-process; version tied to the kafka-clients on your test classpath | the exact image/version you run in production; separate process and network |
| Features | KRaft-based in recent versions; spring-kafka 3.2 docs said the new KIP-848 consumer protocol could not be tested with it | anything the real broker supports (KIP-848, transactions, ACLs/SASL if configured) |
| Other containers | no | same approach for PostgreSQL, LocalStack, Schema Registry |
| Spring Boot integration | properties `spring.embedded.kafka.brokers` | `@ServiceConnection` (Boot 3.1+; the `apache/kafka`-based container supported in recent Boot versions) |

Recommendation: Testcontainers for integration tests of money flows (real Kafka + real PostgreSQL in
the same test, no H2 dialect surprises), with **pinned image versions** and **reusable containers**
(one per test JVM, `static` fields) to keep the suite fast. EmbeddedKafka is fine for quick tests of
listener wiring in libraries.

## 3. What the integration test proves

[`ExecutionListenerIT`](snippets/src/test/java/com/acme/invest/portfolio/ExecutionListenerIT.java):

1. **Idempotency**: the identical record published twice -> position quantity 10, not 20, and one
   row in `processed_event`.
2. **Poison pill**: `"{not-json"` -> ends up in `executions.v1.portfolio-service.dlt` with the
   `kafka_dlt-exception-fqcn` header, instead of blocking the partition.

Further tests worth writing for this service:
- Transient DB failure -> retried, applied once (e.g. stop/start the PostgreSQL container or use a
  failing fake for the first attempt).
- SELL larger than position -> DLT, no partial update (transaction rolled back).
- Rebalance/restart mid-stream -> no lost and no duplicated effects (stop the context, restart, check).
- Ordering per account across many records with concurrency > 1.

Async assertions: use **Awaitility** (`await().atMost(...).untilAsserted(...)`), never
`Thread.sleep`. Use unique keys/accounts per test so tests do not interfere through shared topics.

## 4. Kafka Streams: `TopologyTestDriver`

```java
@Test
void buyThenSellUpdatesAverageCost() {
    var builder = new StreamsBuilder();
    new PositionsTopology().positionsPipeline(builder);
    var props = new Properties();
    props.put(StreamsConfig.APPLICATION_ID_CONFIG, "test");
    props.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "dummy:9092");   // never contacted

    try (var driver = new TopologyTestDriver(builder.build(), props)) {
        var in = driver.createInputTopic("executions.v1", new StringSerializer(), fillSerde.serializer());
        var out = driver.createOutputTopic("positions.v1", new StringDeserializer(), positionSerde.deserializer());

        in.pipeInput(accountId, buy("10", "100.00"));
        in.pipeInput(accountId, sell("4", "120.00"));

        var latest = out.readKeyValuesToMap().get(accountId + "|IE00B4L5Y983");
        assertThat(latest.quantity()).isEqualByComparingTo("6");
        assertThat(latest.costBasis()).isEqualByComparingTo("600.00");   // 1000 - 40 %
    }
}
```

The driver runs the topology synchronously, including state stores and punctuations, with
controllable time (`advanceWallClockTime`, record timestamps): ideal for windowing and grace-period
tests.

## 5. Contract testing of events

Events are an API with **unknown future consumers**. Three complementary mechanisms:

1. **Schema compatibility in CI** (Avro/Protobuf/JSON Schema + registry): the producer's build checks
   the new schema against the registry subject (Confluent's Maven plugin has a compatibility-test goal;
   AWS Glue Schema Registry validates on registration). Production producers run with
   `auto.register.schemas=false` so only CI-approved schemas exist. This catches **structural**
   breaks (removed field, type change, missing default).
2. **Consumer-driven contracts** (Pact message pacts, Spring Cloud Contract messaging): each consumer
   publishes the fields and values it relies on ("portfolio-service needs `executionId`, `side`,
   `quantity` as a decimal string, `price.currency` as ISO 4217"); the producer's build verifies it
   still produces messages satisfying every consumer contract. This catches **semantic** and
   "field we actually use" breaks that compatibility rules allow (e.g. a field becoming always null).
3. **Golden samples**: versioned example payloads (`v1`, `v2`) checked into the producer repo; the
   consumer tests deserialize every historical sample. Cheap and effective for JSON without a
   registry; also protects replays of old data.

Who owns what: the producer owns the schema and its evolution policy; consumers own their contracts;
CI blocks a producer release that breaks a registered contract.

## 6. Testing checklist (say it in the interview)

- Logic unit-tested without Kafka.
- Integration tests on real Kafka + real DB (Testcontainers), covering duplicates, poison pills,
  retries and DLT.
- Streams topologies tested with `TopologyTestDriver` including late/out-of-order records.
- Schemas checked for compatibility in CI; consumer contracts verified on the producer side.
- Observability verified: trace ids propagate through headers, lag and DLT metrics exist.
