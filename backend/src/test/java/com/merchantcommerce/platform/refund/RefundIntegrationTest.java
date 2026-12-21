package com.merchantcommerce.platform.refund;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import com.jayway.jsonpath.JsonPath;
import com.merchantcommerce.platform.TestcontainersConfiguration;
import com.merchantcommerce.platform.common.web.ConflictException;
import com.merchantcommerce.platform.payment.api.WebhookSecret;
import com.merchantcommerce.platform.refund.RefundAttemptService.Started;
import com.merchantcommerce.platform.refund.api.RefundGateway.Result;
import com.merchantcommerce.platform.support.Concurrently;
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
import org.springframework.test.web.servlet.MockMvc;

/** Refunds slice: PRD AC18, AC19, rule 14 and the admin refund operations. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class RefundIntegrationTest {

    private static final long PRICE = 10_000;
    private static final String REFUND_FAILS_ONCE = "4000000000000077";
    private static final String REFUND_TIMEOUT = "4000000000005126";
    private static final String REFUND_DECLINED = "4000000000003063";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    WebhookSecret secret;

    @Autowired
    RefundJob job;

    @Autowired
    RefundAttemptService attempts;

    TestApi api;
    Payments payments;

    @BeforeEach
    void setUp() {
        api = new TestApi(mvc);
        payments = new Payments(mvc, jdbc, secret);
    }

    private record Paid(Cookie customer, String orderId, String paymentAttemptId, List<MerchantAccount> merchants,
                        List<String> merchantOrderIds) {
    }

    /** A customer buys one unit from each of {@code merchantCount} merchants and pays with {@code card}. */
    private Paid paidOrder(int merchantCount, String card) throws Exception {
        List<MerchantAccount> merchants = new ArrayList<>();
        List<Line> lines = new ArrayList<>();
        for (int i = 0; i < merchantCount; i++) {
            MerchantAccount merchant = api.activeMerchant();
            merchants.add(merchant);
            lines.add(new Line(api.stockedProduct(merchant, PRICE, 5), 1, PRICE));
        }
        Cookie customer = api.customer();
        String body = api.checkout(customer, TestApi.newKey(), lines.toArray(Line[]::new))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String orderId = JsonPath.read(body, "$.orderId");
        String attemptBody = payments.pay(customer, orderId, TestApi.newKey(), card)
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String attemptId = JsonPath.read(attemptBody, "$.attemptId");
        payments.deliverWebhooks(attemptId);
        assertThat(payments.attemptStatus(attemptId)).isEqualTo("CAPTURED");
        List<String> merchantOrderIds = new ArrayList<>();
        for (MerchantAccount merchant : merchants) {
            merchantOrderIds.add(jdbc.sql("SELECT id FROM order_merchant_order WHERE customer_order_id = :o AND merchant_id = :m")
                    .param("o", UUID.fromString(orderId)).param("m", UUID.fromString(merchant.merchantId()))
                    .query(UUID.class).single().toString());
        }
        return new Paid(customer, orderId, attemptId, merchants, merchantOrderIds);
    }

    /** Merchant {@code index} rejects its part; returns the resulting obligation. */
    private UUID reject(Paid paid, int index) throws Exception {
        mvc.perform(post("/api/merchant/orders/{id}/reject", paid.merchantOrderIds().get(index)).with(csrf())
                        .cookie(paid.merchants().get(index).session()))
            .andExpect(status().isOk());
        return jdbc.sql("SELECT id FROM refund_obligation WHERE merchant_order_id = :id")
                .param("id", UUID.fromString(paid.merchantOrderIds().get(index))).query(UUID.class).single();
    }

    private String obligationStatus(UUID obligationId) {
        return jdbc.sql("SELECT status FROM refund_obligation WHERE id = :id").param("id", obligationId).query(String.class).single();
    }

    private List<String> attemptStatuses(UUID obligationId) {
        return jdbc.sql("SELECT status FROM refund_attempt WHERE obligation_id = :id ORDER BY created_at")
                .param("id", obligationId).query(String.class).list();
    }

    private long committed(Paid paid) {
        return jdbc.sql("SELECT committed_paise FROM refund_capacity WHERE payment_attempt_id = :id")
                .param("id", UUID.fromString(paid.paymentAttemptId())).query(Long.class).single();
    }

    /** Money the simulated provider actually sent back for this payment. */
    private long providerRefunded(Paid paid) {
        return jdbc.sql("SELECT COALESCE(SUM(amount_paise), 0) FROM paymentsim_refund WHERE attempt_id = :id AND status = 'SUCCEEDED'")
                .param("id", UUID.fromString(paid.paymentAttemptId())).query(Long.class).single();
    }

    private void makeRetryDue(UUID obligationId) {
        jdbc.sql("UPDATE refund_obligation SET next_attempt_at = now() - interval '1 second' WHERE id = :id")
            .param("id", obligationId).update();
    }

    private void makeCheckDue(UUID obligationId) {
        jdbc.sql("UPDATE refund_attempt SET next_check_at = now() - interval '1 second' WHERE obligation_id = :id AND status = 'UNKNOWN'")
            .param("id", obligationId).update();
    }

    // ---------------------------------------------------------------- the normal path

    @Test
    void aRejectedMerchantOrderIsRefundedOnce() throws Exception {
        Paid paid = paidOrder(2, Payments.SUCCESS);
        UUID obligation = reject(paid, 0);
        assertThat(obligationStatus(obligation)).isEqualTo("OUTSTANDING");
        mvc.perform(get("/api/orders/{id}", paid.orderId()).cookie(paid.customer()))
            .andExpect(jsonPath("$.refunds[0].status").value("PENDING"))
            .andExpect(jsonPath("$.refunds[0].amountPaise").value(PRICE));

        job.payBack(obligation);
        job.payBack(obligation);
        job.run();

        assertThat(obligationStatus(obligation)).isEqualTo("REFUNDED");
        assertThat(attemptStatuses(obligation)).containsExactly("SUCCEEDED");
        assertThat(committed(paid)).isEqualTo(PRICE);
        assertThat(providerRefunded(paid)).as("the sibling's share is not refunded").isEqualTo(PRICE);
        mvc.perform(get("/api/orders/{id}", paid.orderId()).cookie(paid.customer()))
            .andExpect(jsonPath("$.refunds.length()").value(1))
            .andExpect(jsonPath("$.refunds[0].status").value("REFUNDED"))
            .andExpect(jsonPath("$.refunds[0].reason").value("MERCHANT_REJECTION"))
            .andExpect(jsonPath("$.status").value("PROCESSING"));
    }

    @Test
    void aSucceededRefundIsFinal() throws Exception {
        Paid paid = paidOrder(1, Payments.SUCCESS);
        UUID obligation = reject(paid, 0);
        job.payBack(obligation);
        UUID attemptId = jdbc.sql("SELECT id FROM refund_attempt WHERE obligation_id = :id").param("id", obligation).query(UUID.class).single();

        assertThat(attempts.recordResult(attemptId, Result.failure("late stray failure"))).isFalse();

        assertThat(attemptStatuses(obligation)).containsExactly("SUCCEEDED");
        assertThat(committed(paid)).isEqualTo(PRICE);
        mvc.perform(post("/api/admin/refunds/{id}/retries", obligation).with(csrf()).cookie(api.admin()))
            .andExpect(status().isConflict());
    }

    // ---------------------------------------------------------------- failure and retry (AC18)

    @Test
    void aFailedAttemptReleasesCapacityAndALaterDistinctAttemptSucceeds() throws Exception { // AC18
        Paid paid = paidOrder(1, REFUND_FAILS_ONCE);
        UUID obligation = reject(paid, 0);

        job.payBack(obligation);
        assertThat(attemptStatuses(obligation)).containsExactly("FAILED");
        assertThat(obligationStatus(obligation)).as("failure never erases the obligation").isEqualTo("OUTSTANDING");
        assertThat(committed(paid)).as("a definitive failure gives the capacity back").isZero();
        job.payBack(obligation);
        assertThat(attemptStatuses(obligation)).as("not due again until its backoff has passed").hasSize(1);

        makeRetryDue(obligation);
        job.run();

        assertThat(attemptStatuses(obligation)).containsExactly("FAILED", "SUCCEEDED");
        assertThat(jdbc.sql("SELECT count(DISTINCT id) FROM refund_attempt WHERE obligation_id = :id")
                .param("id", obligation).query(Long.class).single()).isEqualTo(2);
        assertThat(obligationStatus(obligation)).isEqualTo("REFUNDED");
        assertThat(providerRefunded(paid)).isEqualTo(PRICE);
    }

    @Test
    void repeatedFailuresEscalateAndAnAdminCanStillRetry() throws Exception { // AC18: exhausted → escalated
        Paid paid = paidOrder(1, REFUND_DECLINED);
        UUID obligation = reject(paid, 0);

        for (int i = 0; i < 5; i++) {
            makeRetryDue(obligation);
            job.payBack(obligation);
        }
        assertThat(attemptStatuses(obligation)).hasSize(5).containsOnly("FAILED");
        assertThat(jdbc.sql("SELECT escalated_at IS NOT NULL FROM refund_obligation WHERE id = :id")
                .param("id", obligation).query(Boolean.class).single()).isTrue();
        makeRetryDue(obligation);
        job.run();
        assertThat(attemptStatuses(obligation)).as("no automatic attempts after escalation").hasSize(5);

        Cookie admin = api.admin();
        mvc.perform(get("/api/admin/refunds").cookie(admin))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id == '%s')].failedAttempts".formatted(obligation)).value(5));
        mvc.perform(post("/api/admin/refunds/{id}/retries", obligation).with(csrf()).cookie(admin))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("OUTSTANDING"))
            .andExpect(jsonPath("$.attempts.length()").value(6))
            .andExpect(jsonPath("$.attempts[5].byAdmin").value(true))
            .andExpect(jsonPath("$.attempts[5].failureReason").value("Refund declined by the card issuer"));
        assertThat(jdbc.sql("SELECT count(*) FROM audit_admin_action WHERE action = 'REFUND_RETRY_REQUESTED' AND target_id = :id")
                .param("id", obligation).query(Long.class).single()).isEqualTo(1);
        assertThat(committed(paid)).isZero();
        assertThat(providerRefunded(paid)).isZero();
        mvc.perform(get("/api/orders/{id}", paid.orderId()).cookie(paid.customer()))
            .andExpect(jsonPath("$.refunds[0].status").value("PENDING"));
    }

    // ---------------------------------------------------------------- UNKNOWN (AC18, rule 14)

    @Test
    void aTimedOutRefundIsUnknownHoldsCapacityAndIsReconciledNotRepeated() throws Exception { // AC18
        Paid paid = paidOrder(1, REFUND_TIMEOUT);
        UUID obligation = reject(paid, 0);

        job.payBack(obligation);
        assertThat(attemptStatuses(obligation)).containsExactly("UNKNOWN");
        assertThat(committed(paid)).as("UNKNOWN keeps its capacity: the money may already be back").isEqualTo(PRICE);
        makeRetryDue(obligation);
        job.payBack(obligation);
        assertThat(attemptStatuses(obligation)).as("no new attempt while one is UNKNOWN").hasSize(1);
        mvc.perform(post("/api/admin/refunds/{id}/retries", obligation).with(csrf()).cookie(api.admin()))
            .andExpect(status().isConflict());

        mvc.perform(post("/api/admin/refunds/{id}/reconciliation-requests", obligation).with(csrf()).cookie(api.admin()))
            .andExpect(status().isAccepted());
        job.run();

        assertThat(attemptStatuses(obligation)).containsExactly("SUCCEEDED");
        assertThat(obligationStatus(obligation)).isEqualTo("REFUNDED");
        assertThat(jdbc.sql("SELECT count(*) FROM paymentsim_refund WHERE attempt_id = :id")
                .param("id", UUID.fromString(paid.paymentAttemptId())).query(Long.class).single())
            .as("the provider was asked, not sent a second refund").isEqualTo(1);
    }

    @Test
    void anAttemptTheProviderNeverReceivedIsReplayedWithTheSameIdentity() throws Exception { // rule 14
        Paid paid = paidOrder(1, Payments.SUCCESS);
        UUID obligation = reject(paid, 0);
        // The process "dies" after T6 commits and before the provider call.
        Started started = attempts.startIfDue(obligation).orElseThrow();
        jdbc.sql("UPDATE refund_attempt SET created_at = now() - interval '2 minutes' WHERE id = :id")
            .param("id", started.attemptId()).update();

        job.run(); // stale IN_PROGRESS → UNKNOWN
        assertThat(attemptStatuses(obligation)).containsExactly("UNKNOWN");
        makeCheckDue(obligation);
        job.run(); // provider: NOT_FOUND → resend the same attempt

        assertThat(attemptStatuses(obligation)).containsExactly("SUCCEEDED");
        assertThat(jdbc.sql("SELECT refund_id FROM paymentsim_refund WHERE attempt_id = :id")
                .param("id", UUID.fromString(paid.paymentAttemptId())).query(UUID.class).list())
            .containsExactly(started.attemptId());
        assertThat(obligationStatus(obligation)).isEqualTo("REFUNDED");
    }

    @Test
    void anAttemptUnknownForTooLongEscalatesItsObligation() throws Exception {
        Paid paid = paidOrder(1, REFUND_TIMEOUT);
        UUID obligation = reject(paid, 0);
        job.payBack(obligation);
        jdbc.sql("UPDATE refund_attempt SET unknown_since = now() - interval '31 minutes' WHERE obligation_id = :id")
            .param("id", obligation).update();

        job.run();

        assertThat(jdbc.sql("SELECT escalated_at IS NOT NULL FROM refund_obligation WHERE id = :id")
                .param("id", obligation).query(Boolean.class).single()).isTrue();
        assertThat(attemptStatuses(obligation)).containsExactly("UNKNOWN");
    }

    // ---------------------------------------------------------------- concurrency and limits (AC19)

    @Test
    void manyStartsForOneObligationAtOnceCreateOneAttempt() throws Exception {
        Paid paid = paidOrder(1, Payments.SUCCESS);
        UUID obligation = reject(paid, 0);
        UUID adminId = jdbc.sql("SELECT id FROM identity_user_account WHERE email = :e")
                .param("e", TestApi.ADMIN_EMAIL).query(UUID.class).single();
        AtomicInteger turn = new AtomicInteger();

        var outcomes = Concurrently.run(6, () -> turn.getAndIncrement() % 2 == 0
                ? attempts.startIfDue(obligation)
                : Optional.of(attempts.startByAdmin(obligation, adminId)));

        long started = outcomes.stream().filter(o -> o.succeeded() && o.value().isPresent()).count();
        assertThat(started).isEqualTo(1);
        assertThat(outcomes.stream().filter(o -> !o.succeeded()).map(o -> o.error().getClass()).distinct().toList())
            .allMatch(ConflictException.class::equals);
        assertThat(attemptStatuses(obligation)).containsExactly("IN_PROGRESS");
        assertThat(committed(paid)).isEqualTo(PRICE);
    }

    @Test
    void concurrentRefundsOfOnePaymentNeverExceedWhatItCaptured() throws Exception { // AC19
        Paid paid = paidOrder(3, Payments.SUCCESS);
        List<UUID> obligations = List.of(reject(paid, 0), reject(paid, 1), reject(paid, 2));
        // Pretend the payment captured only enough for two of the three: the limit must hold under concurrency.
        jdbc.sql("UPDATE refund_capacity SET captured_paise = :limit WHERE payment_attempt_id = :id")
            .param("limit", 2 * PRICE).param("id", UUID.fromString(paid.paymentAttemptId())).update();
        AtomicInteger next = new AtomicInteger();

        var outcomes = Concurrently.run(3, () -> attempts.startIfDue(obligations.get(next.getAndIncrement())));

        assertThat(outcomes.stream().filter(o -> o.succeeded() && o.value().isPresent()).count()).isEqualTo(2);
        assertThat(outcomes.stream().filter(o -> !o.succeeded()).map(o -> o.error().getClass().getSimpleName()).toList())
            .containsExactly("RefundLimitExceededException");
        assertThat(committed(paid)).isEqualTo(2 * PRICE);

        UUID leftOut = obligations.stream().filter(o -> attemptStatuses(o).isEmpty()).findFirst().orElseThrow();
        mvc.perform(post("/api/admin/refunds/{id}/retries", leftOut).with(csrf()).cookie(api.admin()))
            .andExpect(status().isUnprocessableContent())
            .andExpect(jsonPath("$.code").value("REFUND_LIMIT_EXCEEDED"));
        assertThat(attemptStatuses(leftOut)).as("rejected explicitly, nothing started").isEmpty();
        job.payBack(leftOut);
        assertThat(jdbc.sql("SELECT escalated_at IS NOT NULL FROM refund_obligation WHERE id = :id")
                .param("id", leftOut).query(Boolean.class).single()).as("the job escalates instead of retrying forever").isTrue();
    }

    // ---------------------------------------------------------------- admin API

    @Test
    void onlyAdminsUseTheRefundApiAndItValidatesItsInput() throws Exception {
        Paid paid = paidOrder(1, Payments.SUCCESS);
        UUID obligation = reject(paid, 0);
        Cookie admin = api.admin();

        mvc.perform(get("/api/admin/refunds").cookie(paid.customer())).andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/refunds/{id}/retries", obligation).with(csrf()).cookie(paid.merchants().getFirst().session()))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/refunds/{id}", obligation).cookie(admin))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.triggerType").value("MERCHANT_REJECTION"))
            .andExpect(jsonPath("$.amountPaise").value(PRICE));
        mvc.perform(get("/api/admin/refunds/{id}", UUID.randomUUID()).cookie(admin)).andExpect(status().isNotFound());
        mvc.perform(get("/api/admin/refunds").param("status", "NOPE").cookie(admin)).andExpect(status().isBadRequest());
        mvc.perform(post("/api/admin/refunds/{id}/reconciliation-requests", obligation).with(csrf()).cookie(admin))
            .andExpect(status().isConflict());
        assertThat(attemptStatuses(obligation)).isEmpty();
    }
}
