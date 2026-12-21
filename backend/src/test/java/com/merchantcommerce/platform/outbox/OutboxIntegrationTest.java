package com.merchantcommerce.platform.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import com.jayway.jsonpath.JsonPath;
import com.merchantcommerce.platform.TestcontainersConfiguration;
import com.merchantcommerce.platform.order.api.OrderEvents;
import com.merchantcommerce.platform.payment.api.WebhookSecret;
import com.merchantcommerce.platform.refund.api.RefundEvents;
import com.merchantcommerce.platform.support.Payments;
import com.merchantcommerce.platform.support.TestApi;
import com.merchantcommerce.platform.support.TestApi.Line;
import com.merchantcommerce.platform.support.TestApi.MerchantAccount;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.web.servlet.MockMvc;

import tools.jackson.databind.json.JsonMapper;

/** Outbox slice: events commit with their change, publish in order, and consumers are idempotent. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class OutboxIntegrationTest {

    private static final long PRICE = 10_000;
    private static final Duration WAIT = Duration.ofSeconds(30);

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    WebhookSecret secret;

    @Autowired
    OutboxRelay relay;

    @Autowired
    KafkaTemplate<String, String> kafka;

    @Autowired
    JsonMapper json;

    TestApi api;
    Payments payments;

    @BeforeEach
    void setUp() {
        api = new TestApi(mvc);
        payments = new Payments(mvc, jdbc, secret);
    }

    private record Paid(Cookie customer, String orderId, MerchantAccount merchant, String merchantOrderId) {
    }

    private Paid paidOrder() throws Exception {
        MerchantAccount merchant = api.activeMerchant();
        String product = api.stockedProduct(merchant, PRICE, 5);
        Cookie customer = api.customer();
        String body = api.checkout(customer, TestApi.newKey(), new Line(product, 1, PRICE))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String orderId = JsonPath.read(body, "$.orderId");
        String attempt = JsonPath.read(payments.pay(customer, orderId, TestApi.newKey(), Payments.SUCCESS)
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.attemptId");
        payments.deliverWebhooks(attempt);
        String merchantOrderId = jdbc.sql("SELECT id::text FROM order_merchant_order WHERE customer_order_id = :id")
                .param("id", UUID.fromString(orderId)).query(String.class).single();
        return new Paid(customer, orderId, merchant, merchantOrderId);
    }

    private void act(Paid paid, String action, int expectedStatus) throws Exception {
        mvc.perform(post("/api/merchant/orders/{id}/{action}", paid.merchantOrderId(), action).with(csrf())
                        .cookie(paid.merchant().session()))
            .andExpect(status().is(expectedStatus));
    }

    private List<String> outboxTypes(UUID aggregateId) {
        return jdbc.sql("SELECT event_type FROM outbox_event WHERE aggregate_id = :id ORDER BY position")
                .param("id", aggregateId).query(String.class).list();
    }

    private UUID obligationOf(Paid paid) {
        return jdbc.sql("SELECT id FROM refund_obligation WHERE merchant_order_id = :id")
                .param("id", UUID.fromString(paid.merchantOrderId())).query(UUID.class).single();
    }

    private List<String> activity(String orderId) {
        return jdbc.sql("SELECT event_type FROM ops_order_activity WHERE customer_order_id = :id ORDER BY occurred_at")
                .param("id", UUID.fromString(orderId)).query(String.class).list();
    }

    /** Runs the relay (which the tests switch off on its timer) until the condition holds. */
    private void publishUntil(String what, BooleanSupplier condition) throws InterruptedException {
        Instant deadline = Instant.now().plus(WAIT);
        while (!condition.getAsBoolean()) {
            assertThat(Instant.now()).as("timed out waiting for: " + what).isBefore(deadline);
            relay.publishDue();
            Thread.sleep(100);
        }
    }

    private void drainBacklog() throws InterruptedException {
        publishUntil("the backlog from other tests to drain",
                () -> jdbc.sql("SELECT count(*) FROM outbox_event WHERE published_at IS NULL AND publish_attempts = 0")
                        .query(Long.class).single() == 0);
    }

    private String envelope(UUID eventId, String eventType, UUID aggregateId, Object payload) {
        return json.writeValueAsString(Map.of("eventId", eventId.toString(), "eventType", eventType, "schemaVersion", 1,
                "aggregateType", "Test", "aggregateId", aggregateId.toString(), "occurredAt", Instant.now().toString(),
                "payload", payload));
    }

    /**
     * Sent after the messages under test with the same key, so it lands behind them on the same
     * partition: once the projection has recorded it, everything before it has been consumed.
     */
    private void sendSentinelAndWait(String topic, UUID key, String orderId) throws Exception {
        UUID sentinel = UUID.randomUUID();
        kafka.send(topic, key.toString(), envelope(sentinel, "TEST_SENTINEL", key, Map.of("customerOrderId", orderId)))
            .get(10, TimeUnit.SECONDS);
        publishUntil("the sentinel to be consumed", () -> jdbc.sql("SELECT count(*) FROM ops_order_activity WHERE event_id = :id")
                .param("id", sentinel).query(Long.class).single() == 1);
    }

    // ---------------------------------------------------------------- producing

    @Test
    void eventsAreWrittenInTheSameTransactionAsTheirChangeAndOnlyThen() throws Exception {
        Paid paid = paidOrder();
        UUID orderId = UUID.fromString(paid.orderId());
        assertThat(outboxTypes(orderId)).containsExactly(OrderEvents.ORDER_PAID);

        act(paid, "ship", 409); // refused: changes nothing, so it records nothing
        assertThat(outboxTypes(orderId)).containsExactly(OrderEvents.ORDER_PAID);

        act(paid, "reject", 200);
        act(paid, "reject", 200); // a repeat changes nothing either
        assertThat(outboxTypes(orderId)).containsExactly(OrderEvents.ORDER_PAID, OrderEvents.MERCHANT_ORDER_REJECTED);
        UUID obligation = obligationOf(paid);
        assertThat(outboxTypes(obligation)).containsExactly(RefundEvents.OBLIGATION_OPENED);
        String payload = jdbc.sql("SELECT payload::text FROM outbox_event WHERE aggregate_id = :id AND event_type = :type")
                .param("id", orderId).param("type", OrderEvents.MERCHANT_ORDER_REJECTED).query(String.class).single();
        assertThat(json.readTree(payload).get("rejectionReason").asString()).isEqualTo("MERCHANT");
        assertThat(json.readTree(payload).get("customerOrderStatus").asString()).isEqualTo("CANCELLED");
    }

    // ---------------------------------------------------------------- consuming

    @Test
    void anOpenedObligationIsRefundedByTheConsumerWithoutWaitingForTheSweep() throws Exception {
        Paid paid = paidOrder();
        act(paid, "reject", 200);
        UUID obligation = obligationOf(paid);

        // RefundJob is off in tests, so only the Kafka consumer can start this refund.
        publishUntil("the refund", () -> "REFUNDED".equals(jdbc.sql("SELECT status FROM refund_obligation WHERE id = :id")
                .param("id", obligation).query(String.class).single()));
        publishUntil("the timeline", () -> activity(paid.orderId()).contains(RefundEvents.REFUNDED));

        assertThat(activity(paid.orderId())).first().isEqualTo(OrderEvents.ORDER_PAID);
        assertThat(activity(paid.orderId())).containsExactlyInAnyOrder(OrderEvents.ORDER_PAID, OrderEvents.MERCHANT_ORDER_REJECTED,
                RefundEvents.OBLIGATION_OPENED, RefundEvents.REFUNDED);
        assertThat(activity(paid.orderId())).last().isEqualTo(RefundEvents.REFUNDED);
        mvc.perform(get("/api/admin/orders/{id}/activity", paid.orderId()).cookie(api.admin()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(4))
            .andExpect(jsonPath("$[0].eventType").value(OrderEvents.ORDER_PAID))
            .andExpect(jsonPath("$[0].details.customerOrderId").value(paid.orderId()));
        mvc.perform(get("/api/admin/orders/{id}/activity", paid.orderId()).cookie(paid.customer()))
            .andExpect(status().isForbidden());
    }

    @Test
    void aRedeliveredEventChangesNothing() throws Exception {
        Paid paid = paidOrder();
        act(paid, "reject", 200);
        UUID obligation = obligationOf(paid);
        publishUntil("the refund", () -> activity(paid.orderId()).contains(RefundEvents.REFUNDED));
        String original = jdbc.sql("""
                SELECT id, payload::text FROM outbox_event WHERE aggregate_id = :id AND event_type = :type
                """)
            .param("id", obligation).param("type", RefundEvents.OBLIGATION_OPENED)
            .query((rs, i) -> envelope(rs.getObject("id", UUID.class), RefundEvents.OBLIGATION_OPENED, obligation,
                    json.readTree(rs.getString("payload"))))
            .single();

        kafka.send(RefundEvents.TOPIC, obligation.toString(), original).get(10, TimeUnit.SECONDS);
        kafka.send(RefundEvents.TOPIC, obligation.toString(), original).get(10, TimeUnit.SECONDS);
        sendSentinelAndWait(RefundEvents.TOPIC, obligation, paid.orderId());

        assertThat(jdbc.sql("SELECT count(*) FROM refund_attempt WHERE obligation_id = :id")
                .param("id", obligation).query(Long.class).single()).as("no second refund attempt").isEqualTo(1);
        assertThat(activity(paid.orderId()).stream().filter(RefundEvents.OBLIGATION_OPENED::equals).count())
            .as("no second timeline entry").isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_dead_letter WHERE record_key = :key")
                .param("key", obligation.toString()).query(Long.class).single())
            .as("a duplicate is skipped, not treated as a failure").isZero();
    }

    @Test
    void aMessageNoConsumerCanReadIsDeadLetteredAndTheConsumersCarryOn() throws Exception {
        Paid paid = paidOrder();
        UUID key = UUID.randomUUID();

        kafka.send(RefundEvents.TOPIC, key.toString(), "this is not an event").get(10, TimeUnit.SECONDS);
        publishUntil("the dead letter", () -> jdbc.sql("""
                SELECT count(*) FROM outbox_dead_letter WHERE topic = :topic AND record_key = :key AND payload = 'this is not an event'
                """).param("topic", RefundEvents.TOPIC + ".DLT").param("key", key.toString()).query(Long.class).single() == 2);
        sendSentinelAndWait(RefundEvents.TOPIC, key, paid.orderId()); // same partition, behind the bad message

        mvc.perform(get("/api/admin/events").cookie(api.admin()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.deadLetters").value(org.hamcrest.Matchers.greaterThanOrEqualTo(2)))
            .andExpect(jsonPath("$.recentDeadLetters[?(@.key == '%s')]".formatted(key)).exists());
    }

    // ---------------------------------------------------------------- relay

    @Test
    void aFailedPublishHoldsBackOnlyLaterEventsOfTheSameAggregate() throws Exception {
        drainBacklog();
        UUID blocked = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        UUID first = insert("not a valid topic name!", blocked);
        UUID second = insert(OrderEvents.TOPIC, blocked);
        UUID unrelated = insert(OrderEvents.TOPIC, other);

        relay.publishDue();

        assertThat(published(unrelated)).isTrue();
        assertThat(published(first)).isFalse();
        assertThat(published(second)).as("must not overtake the failed event of its aggregate").isFalse();
        assertThat(jdbc.sql("SELECT publish_attempts FROM outbox_event WHERE id = :id").param("id", first).query(Integer.class).single())
            .isEqualTo(1);
        mvc.perform(get("/api/admin/events").cookie(api.admin()))
            .andExpect(jsonPath("$.failing[?(@.id == '%s')].lastError".formatted(first)).exists());

        // Fix the cause; once its backoff has passed, both go out, in order.
        jdbc.sql("UPDATE outbox_event SET topic = :topic, next_attempt_at = now() WHERE id = :id")
            .param("topic", OrderEvents.TOPIC).param("id", first).update();
        relay.publishDue();
        assertThat(published(first)).isTrue();
        assertThat(published(second)).isTrue();
        assertThat(jdbc.sql("SELECT published_at <= (SELECT published_at FROM outbox_event WHERE id = :second) FROM outbox_event WHERE id = :first")
                .param("first", first).param("second", second).query(Boolean.class).single()).isTrue();
    }

    /** A hand-made event for an aggregate with no real order, so consumers just record or ignore it. */
    private UUID insert(String topic, UUID aggregateId) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO outbox_event (id, topic, aggregate_type, aggregate_id, event_type, schema_version, payload, occurred_at, next_attempt_at)
                VALUES (:id, :topic, 'Test', :aggregate, 'TEST_EVENT', 1, CAST(:payload AS jsonb), now(), now())
                """)
            .param("id", id).param("topic", topic).param("aggregate", aggregateId)
            .param("payload", "{\"customerOrderId\":\"" + aggregateId + "\"}")
            .update();
        return id;
    }

    private boolean published(UUID eventId) {
        return jdbc.sql("SELECT published_at IS NOT NULL FROM outbox_event WHERE id = :id").param("id", eventId)
                .query(Boolean.class).single();
    }
}
