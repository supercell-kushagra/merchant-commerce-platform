package com.merchantcommerce.platform.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.jayway.jsonpath.JsonPath;
import com.merchantcommerce.platform.TestcontainersConfiguration;
import com.merchantcommerce.platform.common.retry.Backoff;
import com.merchantcommerce.platform.payment.api.WebhookSecret;
import com.merchantcommerce.platform.support.Concurrently;
import com.merchantcommerce.platform.support.Payments;
import com.merchantcommerce.platform.support.StockQueries;
import com.merchantcommerce.platform.support.StockQueries.Counters;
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
import org.springframework.test.web.servlet.MockMvc;

/** Payment slice: PRD AC4, AC5, AC8–AC11, AC23, AC26 and the reconciliation rules. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PaymentIntegrationTest {

    private static final long PRICE = 10_000;

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    WebhookSecret secret;

    @Autowired
    PaymentReconciliationJob reconciliation;

    TestApi api;
    StockQueries stock;
    Payments payments;

    @BeforeEach
    void setUp() {
        api = new TestApi(mvc);
        stock = new StockQueries(jdbc);
        payments = new Payments(mvc, jdbc, secret);
    }

    private record Placed(Cookie customer, String orderId, String product) {
    }

    /** An ACTIVE merchant's product with {@code stockLevel} units; a customer checks out {@code quantity}. */
    private Placed placeOrder(int stockLevel, int quantity) throws Exception {
        MerchantAccount merchant = api.activeMerchant();
        String product = api.stockedProduct(merchant, PRICE, stockLevel);
        return placeOrderFor(product, quantity);
    }

    private Placed placeOrderFor(String product, int quantity) throws Exception {
        Cookie customer = api.customer();
        String body = api.checkout(customer, TestApi.newKey(), new Line(product, quantity, PRICE))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return new Placed(customer, JsonPath.read(body, "$.orderId"), product);
    }

    private String pay(Placed placed, String card) throws Exception {
        String body = payments.pay(placed.customer(), placed.orderId(), TestApi.newKey(), card)
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.attemptId");
    }

    private String orderJson(Placed placed) throws Exception {
        return mvc.perform(get("/api/orders/{id}", placed.orderId()).cookie(placed.customer()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private long attemptsFor(String orderId) {
        return payments.count("SELECT count(*) FROM payment_attempt WHERE customer_order_id = :id", orderId);
    }

    private long obligationsFor(String attemptId) {
        return payments.count("SELECT count(*) FROM refund_obligation WHERE payment_attempt_id = :id", attemptId);
    }

    private long alertsFor(String attemptId, String kind) {
        return jdbc.sql("SELECT count(*) FROM payment_alert WHERE payment_attempt_id = :id AND kind = :kind")
                .param("id", UUID.fromString(attemptId)).param("kind", kind).query(Long.class).single();
    }

    private void set(String sql, String attemptId) {
        jdbc.sql(sql).param("id", UUID.fromString(attemptId)).update();
    }

    // ---------------------------------------------------------------- happy path

    @Test
    void aCaptureFundsTheOrderConsumesStockAndActivatesMerchantOrders() throws Exception { // AC4
        Placed placed = placeOrder(5, 2);

        String attemptId = pay(placed, Payments.SUCCESS);
        assertThat(payments.attemptStatus(attemptId)).isEqualTo("IN_PROGRESS");
        String pending = orderJson(placed);
        assertThat((String) JsonPath.read(pending, "$.paymentStatus")).isEqualTo("IN_PROGRESS");
        assertThat((Object) JsonPath.read(pending, "$.expiresAt")).as("no expiry while paying").isNull();

        assertThat(payments.deliverWebhooks(attemptId)).isEqualTo(1);

        assertThat(payments.attemptStatus(attemptId)).isEqualTo("CAPTURED");
        String paid = orderJson(placed);
        assertThat((String) JsonPath.read(paid, "$.status")).isEqualTo("PROCESSING");
        assertThat((String) JsonPath.read(paid, "$.merchantOrders[0].status")).isEqualTo("PENDING_DECISION");
        assertThat((String) JsonPath.read(paid, "$.merchantOrders[0].decisionDeadline")).isNotNull();
        // on_hand and reserved both drop by the reserved quantity; available is unchanged.
        assertThat(stock.of(placed.product())).isEqualTo(new Counters(3, 0));
    }

    // ---------------------------------------------------------------- idempotency (AC23)

    @Test
    void theSameKeyReplaysTheAttemptAndADifferentCardIsRejected() throws Exception {
        Placed placed = placeOrder(5, 1);
        String key = TestApi.newKey();

        String first = payments.pay(placed.customer(), placed.orderId(), key, Payments.SUCCESS)
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        payments.pay(placed.customer(), placed.orderId(), key, Payments.SUCCESS)
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andExpect(jsonPath("$.attemptId").value((String) JsonPath.read(first, "$.attemptId")));
        payments.pay(placed.customer(), placed.orderId(), key, Payments.DECLINE)
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));

        assertThat(attemptsFor(placed.orderId())).isEqualTo(1);
        assertThat(payments.count("SELECT count(*) FROM paymentsim_charge WHERE attempt_id = :id",
                JsonPath.read(first, "$.attemptId"))).as("provider charged once").isEqualTo(1);
    }

    @Test
    void onlyOneAttemptMayRunAndOthersCannotPayMyOrder() throws Exception { // PRD rule 5, AC14
        Placed placed = placeOrder(5, 1);
        pay(placed, Payments.SUCCESS);

        payments.pay(placed.customer(), placed.orderId(), TestApi.newKey(), Payments.SUCCESS)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_IN_PROGRESS"));
        payments.pay(api.customer(), placed.orderId(), TestApi.newKey(), Payments.SUCCESS)
                .andExpect(status().isNotFound());
        assertThat(attemptsFor(placed.orderId())).isEqualTo(1);
    }

    @Test
    void eightIdenticalRequestsAtOnceCreateOneAttempt() throws Exception {
        Placed placed = placeOrder(5, 1);
        String key = TestApi.newKey();

        List<Concurrently.Outcome<Integer>> outcomes = Concurrently.run(8, () ->
                payments.pay(placed.customer(), placed.orderId(), key, Payments.SUCCESS).andReturn().getResponse().getStatus());

        assertThat(outcomes).allMatch(o -> o.succeeded() && (o.value() == 201 || o.value() == 200));
        assertThat(outcomes.stream().filter(o -> o.value() == 201)).hasSize(1);
        assertThat(attemptsFor(placed.orderId())).isEqualTo(1);
    }

    @Test
    void anAlreadyPaidOrderCannotBePaidAgain() throws Exception {
        Placed placed = placeOrder(5, 1);
        payments.deliverWebhooks(pay(placed, Payments.SUCCESS));

        payments.pay(placed.customer(), placed.orderId(), TestApi.newKey(), Payments.SUCCESS)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_PAID"));
    }

    // ---------------------------------------------------------------- failure and retry (AC5, AC7)

    @Test
    void aDeclineReleasesStockOnceAndARetryReservesAgain() throws Exception {
        Placed placed = placeOrder(5, 2);
        String declined = pay(placed, Payments.DECLINE);
        payments.deliverWebhooks(declined);

        assertThat(payments.attemptStatus(declined)).isEqualTo("FAILED");
        assertThat(stock.of(placed.product())).isEqualTo(new Counters(5, 0));
        String failed = orderJson(placed);
        assertThat((String) JsonPath.read(failed, "$.status")).isEqualTo("PENDING_PAYMENT");
        assertThat((String) JsonPath.read(failed, "$.paymentStatus")).isEqualTo("FAILED");
        Instant retryDeadline = Instant.parse(JsonPath.read(failed, "$.expiresAt"));
        assertThat(retryDeadline).isBetween(Instant.now().plusSeconds(14 * 60), Instant.now().plusSeconds(15 * 60 + 5));

        // A repeated failure event changes nothing (exactly-once release).
        payments.event("evt_" + UUID.randomUUID(), declined, "payment.failed").andExpect(status().isOk());
        assertThat(stock.of(placed.product())).isEqualTo(new Counters(5, 0));

        String retry = pay(placed, Payments.SUCCESS);
        assertThat(stock.of(placed.product())).as("retry re-reserved").isEqualTo(new Counters(5, 2));
        payments.deliverWebhooks(retry);
        assertThat(stock.of(placed.product())).isEqualTo(new Counters(3, 0));
        assertThat((String) JsonPath.read(orderJson(placed), "$.status")).isEqualTo("PROCESSING");
    }

    @Test
    void aRetryFailsCleanlyIfTheStockWasSoldMeanwhile() throws Exception { // AC5
        MerchantAccount merchant = api.activeMerchant();
        String product = api.stockedProduct(merchant, PRICE, 1);
        Placed customerA = placeOrderFor(product, 1);
        payments.deliverWebhooks(pay(customerA, Payments.DECLINE));

        Placed customerB = placeOrderFor(product, 1); // buys the last unit A just released

        payments.pay(customerA.customer(), customerA.orderId(), TestApi.newKey(), Payments.SUCCESS)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OUT_OF_STOCK"));
        assertThat(attemptsFor(customerA.orderId())).as("no attempt started").isEqualTo(1);
        assertThat(stock.of(product)).as("only B's reservation").isEqualTo(new Counters(1, 1));
        assertThat(customerB.orderId()).isNotEqualTo(customerA.orderId());
    }

    // ---------------------------------------------------------------- UNKNOWN and reconciliation (AC8)

    @Test
    void aProviderTimeoutIsUnknownKeepsTheStockAndReconciliationFindsTheCapture() throws Exception {
        Placed placed = placeOrder(5, 2);
        String body = payments.pay(placed.customer(), placed.orderId(), TestApi.newKey(), Payments.TIMEOUT)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("UNKNOWN"))
                .andReturn().getResponse().getContentAsString();
        String attemptId = JsonPath.read(body, "$.attemptId");

        assertThat(stock.of(placed.product())).as("still reserved").isEqualTo(new Counters(5, 2));
        assertThat((Object) JsonPath.read(orderJson(placed), "$.expiresAt")).as("UNKNOWN never expires").isNull();
        payments.pay(placed.customer(), placed.orderId(), TestApi.newKey(), Payments.SUCCESS)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_IN_PROGRESS"));

        set("UPDATE payment_attempt SET next_reconcile_at = now() WHERE id = :id", attemptId);
        reconciliation.run();

        assertThat(payments.attemptStatus(attemptId)).isEqualTo("CAPTURED");
        assertThat((String) JsonPath.read(orderJson(placed), "$.status")).isEqualTo("PROCESSING");
        assertThat(stock.of(placed.product())).isEqualTo(new Counters(3, 0));
    }

    @Test
    void aMissingCallbackBecomesUnknownIsRetriedWithBackoffAndThenEscalated() throws Exception {
        Placed placed = placeOrder(5, 1);
        String attemptId = pay(placed, Payments.NO_RESPONSE);
        set("UPDATE payment_attempt SET created_at = now() - interval '2 minutes' WHERE id = :id", attemptId);

        reconciliation.run();
        assertThat(payments.attemptStatus(attemptId)).as("no callback in time").isEqualTo("UNKNOWN");

        set("UPDATE payment_attempt SET next_reconcile_at = now() WHERE id = :id", attemptId);
        reconciliation.run();
        assertThat(payments.attemptStatus(attemptId)).as("provider still pending").isEqualTo("UNKNOWN");
        assertThat(payments.count("SELECT reconcile_count FROM payment_attempt WHERE id = :id", attemptId)).isEqualTo(1);
        assertThat(payments.count("SELECT count(*) FROM payment_attempt WHERE id = :id AND next_reconcile_at > now()", attemptId))
                .as("next check scheduled later").isEqualTo(1);

        set("UPDATE payment_attempt SET unknown_since = now() - interval '31 minutes' WHERE id = :id", attemptId);
        reconciliation.run();
        reconciliation.run();
        assertThat(alertsFor(attemptId, "UNKNOWN_ESCALATED")).isEqualTo(1);
        assertThat(payments.attemptStatus(attemptId)).isEqualTo("UNKNOWN");
        assertThat(stock.of(placed.product())).as("escalation releases nothing").isEqualTo(new Counters(5, 1));
    }

    @Test
    void aChargeTheProviderNeverReceivedIsADefinitiveFailure() throws Exception {
        Placed placed = placeOrder(5, 1);
        String attemptId = pay(placed, Payments.NO_RESPONSE);
        // As if our process crashed after committing the attempt but before the provider got the call.
        set("DELETE FROM paymentsim_charge WHERE attempt_id = :id", attemptId);
        set("UPDATE payment_attempt SET created_at = now() - interval '2 minutes' WHERE id = :id", attemptId);
        reconciliation.run();
        set("UPDATE payment_attempt SET next_reconcile_at = now() WHERE id = :id", attemptId);
        reconciliation.run();

        assertThat(payments.attemptStatus(attemptId)).isEqualTo("FAILED");
        assertThat(stock.of(placed.product())).isEqualTo(new Counters(5, 0));
        assertThat((String) JsonPath.read(orderJson(placed), "$.paymentStatus")).isEqualTo("FAILED");
    }

    // ---------------------------------------------------------------- webhook safety (AC11)

    @Test
    void forgedOrStaleWebhooksChangeNothing() throws Exception {
        Placed placed = placeOrder(5, 1);
        String attemptId = pay(placed, Payments.NO_RESPONSE);
        String body = Payments.eventBody("evt_" + UUID.randomUUID(), attemptId, "payment.captured");

        payments.webhook(body, null).andExpect(status().isUnauthorized());
        payments.webhook(body, "t=" + Instant.now().getEpochSecond() + ",v1=" + "0".repeat(64)).andExpect(status().isUnauthorized());
        // A genuine but old webhook, replayed 10 minutes later.
        payments.webhook(body, payments.signature(body, Instant.now().minusSeconds(600))).andExpect(status().isUnauthorized());
        String tampered = body.replace("payment.captured", "payment.failed");
        payments.webhook(tampered, payments.signature(body, Instant.now())).andExpect(status().isUnauthorized());

        assertThat(payments.attemptStatus(attemptId)).isEqualTo("IN_PROGRESS");
        assertThat(payments.count("SELECT count(*) FROM payment_webhook_event WHERE payment_attempt_id = :id", attemptId)).isZero();
        assertThat(stock.of(placed.product())).isEqualTo(new Counters(5, 1));
    }

    @Test
    void aRedeliveredEventAppliesOnceAndALateFailureCannotReverseACapture() throws Exception {
        Placed placed = placeOrder(5, 2);
        String attemptId = pay(placed, Payments.DUPLICATE_EVENTS);

        assertThat(payments.deliverWebhooks(attemptId)).as("capture, same capture again, stray failure").isEqualTo(3);

        assertThat(payments.attemptStatus(attemptId)).isEqualTo("CAPTURED");
        assertThat((String) JsonPath.read(orderJson(placed), "$.status")).isEqualTo("PROCESSING");
        assertThat(stock.of(placed.product())).as("consumed once").isEqualTo(new Counters(3, 0));
        assertThat(payments.count("SELECT count(*) FROM payment_webhook_event WHERE payment_attempt_id = :id", attemptId))
                .as("two distinct event IDs recorded").isEqualTo(2);
    }

    @Test
    void theSameEventArrivingFiveTimesAtOnceIsAppliedOnce() throws Exception {
        Placed placed = placeOrder(5, 2);
        String attemptId = pay(placed, Payments.NO_RESPONSE);
        String eventId = "evt_" + UUID.randomUUID();

        List<Concurrently.Outcome<Integer>> outcomes = Concurrently.run(5, () ->
                payments.event(eventId, attemptId, "payment.captured").andReturn().getResponse().getStatus());

        assertThat(outcomes).allMatch(o -> o.succeeded() && o.value() == 200);
        assertThat(stock.of(placed.product())).isEqualTo(new Counters(3, 0));
        assertThat(payments.count("""
                SELECT count(*) FROM inventory_movement WHERE kind = 'CONSUME' AND reason LIKE '%' || CAST(:id AS text)
                """, attemptId)).isEqualTo(1);
    }

    /**
     * The inbox can't help here: five DIFFERENT events (say, a webhook and reconciliation) report the
     * same capture at once. The order and attempt row locks make them queue; the first funds the
     * order, the rest see CAPTURED and do nothing. Without the locks, the losers would wrongly treat
     * the capture as "non-funding" and create refunds for a valid payment.
     */
    @Test
    void fiveDifferentReportsOfTheSameCaptureAtOnceFundExactlyOnce() throws Exception {
        Placed placed = placeOrder(5, 2);
        String attemptId = pay(placed, Payments.NO_RESPONSE);

        List<Concurrently.Outcome<Integer>> outcomes = Concurrently.run(5, () ->
                payments.event("evt_" + UUID.randomUUID(), attemptId, "payment.captured").andReturn().getResponse().getStatus());

        assertThat(outcomes).allMatch(o -> o.succeeded() && o.value() == 200);
        assertThat(payments.count("SELECT count(*) FROM payment_attempt WHERE id = :id AND funding", attemptId)).isEqualTo(1);
        assertThat(obligationsFor(attemptId)).as("no refund for a valid payment").isZero();
        assertThat(alertsFor(attemptId, "NON_FUNDING_CAPTURE")).isZero();
        assertThat(stock.of(placed.product())).isEqualTo(new Counters(3, 0));
    }

    // ---------------------------------------------------------------- non-funding captures (AC9, AC10)

    @Test
    void aLateCaptureAfterAFailureIsRefundedAndNeverFunds() throws Exception { // AC9
        Placed placed = placeOrder(5, 2);
        String attemptId = pay(placed, Payments.DECLINE);
        payments.deliverWebhooks(attemptId);

        payments.event("evt_" + UUID.randomUUID(), attemptId, "payment.captured").andExpect(status().isOk());
        payments.event("evt_" + UUID.randomUUID(), attemptId, "payment.captured").andExpect(status().isOk());

        assertThat(payments.attemptStatus(attemptId)).isEqualTo("CAPTURED");
        assertThat(payments.count("SELECT count(*) FROM payment_attempt WHERE id = :id AND funding", attemptId)).isZero();
        assertThat(obligationsFor(attemptId)).isEqualTo(1);
        assertThat(payments.count("SELECT amount_paise FROM refund_obligation WHERE payment_attempt_id = :id", attemptId))
                .as("full captured amount").isEqualTo(2 * PRICE);
        assertThat(alertsFor(attemptId, "NON_FUNDING_CAPTURE")).isEqualTo(1);
        assertThat(stock.of(placed.product())).as("no stock consumed").isEqualTo(new Counters(5, 0));
        String order = orderJson(placed);
        assertThat((String) JsonPath.read(order, "$.status")).isEqualTo("PENDING_PAYMENT");
        assertThat((String) JsonPath.read(order, "$.merchantOrders[0].status")).isEqualTo("UNFUNDED");
    }

    @Test
    void whenTwoAttemptsCaptureOnlyTheFirstEligibleOneFunds() throws Exception { // AC10
        Placed placed = placeOrder(5, 1);
        String first = pay(placed, Payments.DECLINE);
        payments.deliverWebhooks(first);
        String second = pay(placed, Payments.SUCCESS);
        payments.deliverWebhooks(second);

        payments.event("evt_" + UUID.randomUUID(), first, "payment.captured").andExpect(status().isOk());

        assertThat(payments.count("SELECT count(*) FROM payment_attempt WHERE id = :id AND funding", second)).isEqualTo(1);
        assertThat(payments.count("SELECT count(*) FROM payment_attempt WHERE id = :id AND funding", first)).isZero();
        assertThat(obligationsFor(first)).isEqualTo(1);
        assertThat(obligationsFor(second)).isZero();
        assertThat(alertsFor(first, "NON_FUNDING_CAPTURE")).isEqualTo(1);
        assertThat(stock.of(placed.product())).as("consumed once, by the funding attempt").isEqualTo(new Counters(4, 0));
    }

    // ---------------------------------------------------------------- administrators (AC26)

    @Test
    void adminsCanAskForReconciliationButCannotDecideAnUnknownPayment() throws Exception {
        Placed placed = placeOrder(5, 1);
        String attemptId = JsonPath.read(payments.pay(placed.customer(), placed.orderId(), TestApi.newKey(), Payments.TIMEOUT)
                .andReturn().getResponse().getContentAsString(), "$.attemptId");
        // The provider "loses" the charge's final state for now, so reconciliation can't finish yet.
        set("UPDATE paymentsim_charge SET status = 'PENDING' WHERE attempt_id = :id", attemptId);
        Cookie admin = api.admin();

        mvc.perform(get("/api/admin/payments/attention").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.attemptId == '%s')].status".formatted(attemptId)).value("UNKNOWN"));
        mvc.perform(post("/api/admin/payments/{id}/reconciliation-requests", attemptId).with(csrf()).cookie(admin))
                .andExpect(status().isAccepted());
        // "Due now" (within a few seconds: the app's clock and the database container's clock differ slightly).
        assertThat(payments.count("""
                SELECT count(*) FROM payment_attempt WHERE id = :id AND next_reconcile_at <= now() + interval '5 seconds'
                """, attemptId)).isEqualTo(1);
        assertThat(payments.count("SELECT count(*) FROM audit_admin_action WHERE target_id = :id", attemptId)).isEqualTo(1);

        // Asking changes no outcome: still UNKNOWN, stock still held.
        assertThat(payments.attemptStatus(attemptId)).isEqualTo("UNKNOWN");
        assertThat(stock.of(placed.product())).isEqualTo(new Counters(5, 1));
        // There is no operation to mark a payment failed.
        mvc.perform(post("/api/admin/payments/{id}/mark-failed", attemptId).with(csrf()).cookie(admin))
                .andExpect(status().isNotFound());
        assertThat(payments.attemptStatus(attemptId)).isEqualTo("UNKNOWN");

        mvc.perform(post("/api/admin/payments/{id}/escalation", attemptId).with(csrf()).cookie(admin))
                .andExpect(status().isNoContent());
        assertThat(alertsFor(attemptId, "UNKNOWN_ESCALATED")).isEqualTo(1);

        mvc.perform(post("/api/admin/payments/{id}/reconciliation-requests", attemptId).with(csrf()).cookie(placed.customer()))
                .andExpect(status().isForbidden());
    }
}
