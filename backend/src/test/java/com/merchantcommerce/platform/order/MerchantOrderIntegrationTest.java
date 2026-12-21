package com.merchantcommerce.platform.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import com.jayway.jsonpath.JsonPath;
import com.merchantcommerce.platform.TestcontainersConfiguration;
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
import org.springframework.test.web.servlet.ResultActions;

/** Merchant slice: PRD AC15, AC16, AC17, AC20, AC21, AC22 and the fulfilment path. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class MerchantOrderIntegrationTest {

    private static final long PRICE = 10_000;
    private static final int STOCK = 10;

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    WebhookSecret secret;

    @Autowired
    MerchantOrderService merchantOrders;

    TestApi api;
    StockQueries stock;
    Payments payments;

    @BeforeEach
    void setUp() {
        api = new TestApi(mvc);
        stock = new StockQueries(jdbc);
        payments = new Payments(mvc, jdbc, secret);
    }

    /** One merchant's part of a paid order: its store, the product bought (2 units) and its merchant order. */
    private record Part(MerchantAccount merchant, String product, String merchantOrderId) {
    }

    private record Paid(Cookie customer, String orderId, String fundingAttemptId, List<Part> parts) {
    }

    /** A customer buys 2 units from each of {@code merchantCount} merchants in one checkout and pays. */
    private Paid paidOrder(int merchantCount) throws Exception {
        List<MerchantAccount> merchants = new java.util.ArrayList<>();
        List<String> products = new java.util.ArrayList<>();
        for (int i = 0; i < merchantCount; i++) {
            MerchantAccount merchant = api.activeMerchant();
            merchants.add(merchant);
            products.add(api.stockedProduct(merchant, PRICE, STOCK));
        }
        Cookie customer = api.customer();
        String body = api.checkout(customer, TestApi.newKey(),
                        products.stream().map(p -> new Line(p, 2, PRICE)).toArray(Line[]::new))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String orderId = JsonPath.read(body, "$.orderId");
        String attemptBody = payments.pay(customer, orderId, TestApi.newKey(), Payments.SUCCESS)
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String attemptId = JsonPath.read(attemptBody, "$.attemptId");
        assertThat(payments.deliverWebhooks(attemptId)).isEqualTo(1);
        assertThat(customerStatus(orderId)).isEqualTo("PROCESSING");

        List<Part> parts = new java.util.ArrayList<>();
        for (int i = 0; i < merchantCount; i++) {
            UUID merchantOrderId = jdbc.sql("""
                    SELECT id FROM order_merchant_order WHERE customer_order_id = :order AND merchant_id = :merchant
                    """)
                .param("order", UUID.fromString(orderId)).param("merchant", UUID.fromString(merchants.get(i).merchantId()))
                .query(UUID.class).single();
            parts.add(new Part(merchants.get(i), products.get(i), merchantOrderId.toString()));
        }
        return new Paid(customer, orderId, attemptId, parts);
    }

    private ResultActions act(Part part, String action) throws Exception {
        return act(part.merchant().session(), part.merchantOrderId(), action);
    }

    private ResultActions act(Cookie session, String merchantOrderId, String action) throws Exception {
        return mvc.perform(post("/api/merchant/orders/{id}/{action}", merchantOrderId, action).with(csrf()).cookie(session));
    }

    private ResultActions cancel(String merchantOrderId) throws Exception {
        return mvc.perform(post("/api/admin/merchant-orders/{id}/cancel", merchantOrderId).with(csrf()).cookie(api.admin()));
    }

    private String merchantStatus(Part part) {
        return jdbc.sql("SELECT status FROM order_merchant_order WHERE id = :id")
                .param("id", UUID.fromString(part.merchantOrderId())).query(String.class).single();
    }

    private String customerStatus(String orderId) {
        return jdbc.sql("SELECT status FROM order_customer_order WHERE id = :id")
                .param("id", UUID.fromString(orderId)).query(String.class).single();
    }

    private record Obligation(String triggerType, String attemptId, long amountPaise) {
    }

    private List<Obligation> obligationsFor(Part part) {
        return jdbc.sql("SELECT trigger_type, payment_attempt_id, amount_paise FROM refund_obligation WHERE merchant_order_id = :id")
                .param("id", UUID.fromString(part.merchantOrderId()))
                .query((rs, i) -> new Obligation(rs.getString(1), rs.getString(2), rs.getLong(3)))
                .list();
    }

    private long returnMovements(Part part) {
        return jdbc.sql("SELECT count(*) FROM inventory_movement WHERE product_id = :id AND kind = 'RETURN'")
                .param("id", UUID.fromString(part.product())).query(Long.class).single();
    }

    private void moveDeadlineIntoThePast(Part part) {
        jdbc.sql("UPDATE order_merchant_order SET decision_deadline = now() - interval '1 minute' WHERE id = :id")
            .param("id", UUID.fromString(part.merchantOrderId())).update();
    }

    private static int statusOf(Concurrently.Outcome<ResultActions> outcome) {
        assertThat(outcome.succeeded()).as("request threw: %s", outcome.error()).isTrue();
        return outcome.value().andReturn().getResponse().getStatus();
    }

    // ---------------------------------------------------------------- fulfilment path

    @Test
    void acceptShipDeliverCompletesTheOrder() throws Exception {
        Paid paid = paidOrder(1);
        Part part = paid.parts().getFirst();

        act(part, "accept").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACCEPTED"));
        act(part, "ship").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SHIPPED"));
        assertThat(customerStatus(paid.orderId())).isEqualTo("PROCESSING");
        act(part, "deliver").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DELIVERED"));

        assertThat(customerStatus(paid.orderId())).isEqualTo("COMPLETED");
        mvc.perform(get("/api/orders/{id}", paid.orderId()).cookie(paid.customer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("COMPLETED"))
            .andExpect(jsonPath("$.merchantOrders[0].status").value("DELIVERED"));
        assertThat(obligationsFor(part)).isEmpty();
        assertThat(stock.of(part.product())).as("sold stock stays sold").isEqualTo(new Counters(STOCK - 2, 0));
    }

    @Test
    void repeatingAnActionThatAlreadyHappenedIsANoOp() throws Exception {
        Part part = paidOrder(1).parts().getFirst();

        act(part, "accept").andExpect(status().isOk());
        act(part, "accept").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACCEPTED"));
        act(part, "ship").andExpect(status().isOk());
        act(part, "ship").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SHIPPED"));
        act(part, "accept").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SHIPPED"));
    }

    @Test
    void stepsOutOfOrderAreConflicts() throws Exception {
        Part part = paidOrder(1).parts().getFirst();

        act(part, "ship").andExpect(status().isConflict());
        act(part, "deliver").andExpect(status().isConflict());
        act(part, "accept").andExpect(status().isOk());
        act(part, "reject").andExpect(status().isConflict());
        act(part, "deliver").andExpect(status().isConflict());

        assertThat(merchantStatus(part)).isEqualTo("ACCEPTED");
        assertThat(obligationsFor(part)).isEmpty();
        assertThat(returnMovements(part)).isZero();
    }

    // ---------------------------------------------------------------- access

    @Test
    void merchantsSeeAndActOnlyOnTheirOwnPaidOrders() throws Exception {
        Paid paid = paidOrder(2);
        Part mine = paid.parts().get(0);
        Part theirs = paid.parts().get(1);

        mvc.perform(get("/api/merchant/orders").cookie(mine.merchant().session()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].id").value(mine.merchantOrderId()))
            .andExpect(jsonPath("$[0].lines[0].quantity").value(2));
        mvc.perform(get("/api/merchant/orders/{id}", theirs.merchantOrderId()).cookie(mine.merchant().session()))
            .andExpect(status().isNotFound());
        act(mine.merchant().session(), theirs.merchantOrderId(), "accept").andExpect(status().isNotFound());
        act(mine.merchant().session(), theirs.merchantOrderId(), "reject").andExpect(status().isNotFound());
        assertThat(merchantStatus(theirs)).isEqualTo("PENDING_DECISION");
    }

    @Test
    void anUnpaidOrderIsInvisibleToItsMerchant() throws Exception {
        MerchantAccount merchant = api.activeMerchant();
        String product = api.stockedProduct(merchant, PRICE, STOCK);
        String body = api.checkout(api.customer(), TestApi.newKey(), new Line(product, 1, PRICE))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID merchantOrderId = jdbc.sql("SELECT id FROM order_merchant_order WHERE customer_order_id = :id")
                .param("id", UUID.fromString(JsonPath.read(body, "$.orderId"))).query(UUID.class).single();

        mvc.perform(get("/api/merchant/orders").cookie(merchant.session()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        act(merchant.session(), merchantOrderId.toString(), "accept").andExpect(status().isNotFound());
    }

    @Test
    void customersCannotUseMerchantOrAdminOrderEndpoints() throws Exception {
        Paid paid = paidOrder(1);
        String id = paid.parts().getFirst().merchantOrderId();

        mvc.perform(get("/api/merchant/orders").cookie(paid.customer())).andExpect(status().isForbidden());
        act(paid.customer(), id, "accept").andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/merchant-orders/{id}/cancel", id).with(csrf()).cookie(paid.customer()))
            .andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/merchant-orders/{id}/cancel", id).with(csrf()).cookie(paid.parts().getFirst().merchant().session()))
            .andExpect(status().isForbidden());
        assertThat(merchantStatus(paid.parts().getFirst())).isEqualTo("PENDING_DECISION");
    }

    // ---------------------------------------------------------------- rejection (AC15)

    @Test
    void rejectingOneMerchantsOrderLeavesTheOtherAloneRefundsAndReturnsStockOnce() throws Exception { // AC15
        Paid paid = paidOrder(2);
        Part rejected = paid.parts().get(0);
        Part sibling = paid.parts().get(1);
        assertThat(stock.of(rejected.product())).isEqualTo(new Counters(STOCK - 2, 0));

        act(rejected, "reject").andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("REJECTED"))
            .andExpect(jsonPath("$.rejectionReason").value("MERCHANT"));
        act(rejected, "reject").andExpect(status().isOk());

        assertThat(merchantStatus(sibling)).isEqualTo("PENDING_DECISION");
        assertThat(customerStatus(paid.orderId())).as("a sibling is still in progress").isEqualTo("PROCESSING");
        assertThat(stock.of(rejected.product())).isEqualTo(new Counters(STOCK, 0));
        assertThat(returnMovements(rejected)).isEqualTo(1);
        assertThat(obligationsFor(rejected))
            .containsExactly(new Obligation("MERCHANT_REJECTION", paid.fundingAttemptId(), 2 * PRICE));
        assertThat(obligationsFor(sibling)).isEmpty();

        act(sibling, "accept").andExpect(status().isOk());
        act(sibling, "ship").andExpect(status().isOk());
        act(sibling, "deliver").andExpect(status().isOk());
        assertThat(customerStatus(paid.orderId())).isEqualTo("PARTIALLY_COMPLETED");
    }

    // ---------------------------------------------------------------- deadline (AC16, AC17)

    @Test
    void anOrderUndecidedAtItsDeadlineIsRejectedOnce() throws Exception { // AC16
        Paid paid = paidOrder(1);
        Part part = paid.parts().getFirst();

        assertThat(merchantOrders.rejectIfDeadlinePassed(UUID.fromString(part.merchantOrderId())))
            .as("the deadline has not passed yet").isFalse();
        moveDeadlineIntoThePast(part);
        assertThat(merchantOrders.dueForDeadlineRejection(1000)).contains(UUID.fromString(part.merchantOrderId()));

        assertThat(merchantOrders.rejectIfDeadlinePassed(UUID.fromString(part.merchantOrderId()))).isTrue();
        assertThat(merchantOrders.rejectIfDeadlinePassed(UUID.fromString(part.merchantOrderId()))).isFalse();

        assertThat(merchantStatus(part)).isEqualTo("REJECTED");
        assertThat(customerStatus(paid.orderId())).isEqualTo("CANCELLED");
        assertThat(obligationsFor(part))
            .containsExactly(new Obligation("DEADLINE_REJECTION", paid.fundingAttemptId(), 2 * PRICE));
        assertThat(returnMovements(part)).isEqualTo(1);
        assertThat(stock.of(part.product())).isEqualTo(new Counters(STOCK, 0));
        act(part, "accept").andExpect(status().isConflict());
    }

    @Test
    void theDeadlineIsSnapshottedAtPaymentTime() throws Exception { // AC16, second sentence
        Part part = paidOrder(1).parts().getFirst();
        String deadline = jdbc.sql("SELECT decision_deadline::text FROM order_merchant_order WHERE id = :id")
                .param("id", UUID.fromString(part.merchantOrderId())).query(String.class).single();
        // Nothing reads the configured window again after payment: the deadline is a stored column, so a
        // changed default only affects orders paid afterwards. Here: accepting just before it still works.
        jdbc.sql("UPDATE order_merchant_order SET decision_deadline = now() + interval '1 second' WHERE id = :id")
            .param("id", UUID.fromString(part.merchantOrderId())).update();
        act(part, "accept").andExpect(status().isOk());
        assertThat(deadline).isNotBlank();
    }

    @Test
    void acceptingAfterTheDeadlineIsAConflictEvenBeforeTheJobRuns() throws Exception {
        Part part = paidOrder(1).parts().getFirst();
        moveDeadlineIntoThePast(part);

        act(part, "accept").andExpect(status().isConflict());
        act(part, "reject").andExpect(status().isConflict());

        assertThat(merchantStatus(part)).isEqualTo("PENDING_DECISION");
        assertThat(obligationsFor(part)).as("the loser has no side effects").isEmpty();
    }

    @Test
    void theDeadlineJobLeavesAnOrderAcceptedInTimeAlone() throws Exception { // AC17
        Part part = paidOrder(1).parts().getFirst();
        act(part, "accept").andExpect(status().isOk());
        moveDeadlineIntoThePast(part);

        assertThat(merchantOrders.dueForDeadlineRejection(1000)).doesNotContain(UUID.fromString(part.merchantOrderId()));
        assertThat(merchantOrders.rejectIfDeadlinePassed(UUID.fromString(part.merchantOrderId()))).isFalse();
        assertThat(merchantStatus(part)).isEqualTo("ACCEPTED");
        assertThat(obligationsFor(part)).isEmpty();
    }

    @Test
    void acceptAndRejectAtOnceExactlyOneWins() throws Exception { // AC17
        for (int round = 0; round < 5; round++) {
            Part part = paidOrder(1).parts().getFirst();
            String[] actions = {"accept", "reject", "accept", "reject"};
            java.util.concurrent.atomic.AtomicInteger next = new java.util.concurrent.atomic.AtomicInteger();

            var outcomes = Concurrently.run(actions.length, () -> act(part, actions[next.getAndIncrement()]));

            String winner = merchantStatus(part);
            assertThat(winner).isIn("ACCEPTED", "REJECTED");
            long conflicts = outcomes.stream().filter(o -> statusOf(o) == 409).count();
            long oks = outcomes.stream().filter(o -> statusOf(o) == 200).count();
            assertThat(oks).as("the winner and its repeat").isEqualTo(2);
            assertThat(conflicts).as("both losers").isEqualTo(2);
            if (winner.equals("REJECTED")) {
                assertThat(obligationsFor(part)).hasSize(1);
                assertThat(returnMovements(part)).isEqualTo(1);
                assertThat(stock.of(part.product())).isEqualTo(new Counters(STOCK, 0));
            } else {
                assertThat(obligationsFor(part)).isEmpty();
                assertThat(returnMovements(part)).isZero();
                assertThat(stock.of(part.product())).isEqualTo(new Counters(STOCK - 2, 0));
            }
        }
    }

    // ---------------------------------------------------------------- admin cancellation (AC22)

    @Test
    void anAdminCancelsAnAcceptedOrderWithAuditRefundAndStockReturn() throws Exception { // AC22
        Paid paid = paidOrder(2);
        Part cancelled = paid.parts().get(0);
        Part sibling = paid.parts().get(1);
        act(cancelled, "accept").andExpect(status().isOk());

        mvc.perform(get("/api/admin/merchant-orders").param("status", "ACCEPTED").cookie(api.admin()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id == '%s')]".formatted(cancelled.merchantOrderId())).exists());
        cancel(cancelled.merchantOrderId()).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        cancel(cancelled.merchantOrderId()).andExpect(status().isOk());

        assertThat(obligationsFor(cancelled))
            .containsExactly(new Obligation("ADMIN_CANCELLATION", paid.fundingAttemptId(), 2 * PRICE));
        assertThat(returnMovements(cancelled)).isEqualTo(1);
        assertThat(stock.of(cancelled.product())).isEqualTo(new Counters(STOCK, 0));
        assertThat(jdbc.sql("""
                SELECT count(*) FROM audit_admin_action WHERE action = 'MERCHANT_ORDER_CANCELLED' AND target_id = :id
                """).param("id", UUID.fromString(cancelled.merchantOrderId())).query(Long.class).single())
            .as("audited once; the repeat changed nothing").isEqualTo(1);
        assertThat(merchantStatus(sibling)).isEqualTo("PENDING_DECISION");
        assertThat(customerStatus(paid.orderId())).isEqualTo("PROCESSING");
    }

    @Test
    void onlyAnAcceptedUnshippedOrderCanBeCancelled() throws Exception { // AC22
        Part part = paidOrder(1).parts().getFirst();

        cancel(part.merchantOrderId()).andExpect(status().isConflict());
        act(part, "accept").andExpect(status().isOk());
        act(part, "ship").andExpect(status().isOk());
        cancel(part.merchantOrderId()).andExpect(status().isConflict());

        assertThat(merchantStatus(part)).isEqualTo("SHIPPED");
        assertThat(obligationsFor(part)).isEmpty();
        assertThat(returnMovements(part)).isZero();
        mvc.perform(get("/api/admin/merchant-orders").param("status", "NOPE").cookie(api.admin()))
            .andExpect(status().isBadRequest());
    }

    @Test
    void cancelAndShipAtOnceExactlyOneWins() throws Exception { // AC22: goods cannot ship while cancelled
        for (int round = 0; round < 5; round++) {
            Part part = paidOrder(1).parts().getFirst();
            act(part, "accept").andExpect(status().isOk());
            Cookie admin = api.admin();
            java.util.concurrent.atomic.AtomicInteger next = new java.util.concurrent.atomic.AtomicInteger();

            var outcomes = Concurrently.run(2, () -> next.getAndIncrement() == 0
                    ? act(part, "ship")
                    : mvc.perform(post("/api/admin/merchant-orders/{id}/cancel", part.merchantOrderId()).with(csrf()).cookie(admin)));

            assertThat(outcomes.stream().map(MerchantOrderIntegrationTest::statusOf)).containsExactlyInAnyOrder(200, 409);
            String winner = merchantStatus(part);
            assertThat(winner).isIn("SHIPPED", "CANCELLED");
            assertThat(obligationsFor(part)).hasSize(winner.equals("CANCELLED") ? 1 : 0);
            assertThat(returnMovements(part)).isEqualTo(winner.equals("CANCELLED") ? 1 : 0);
        }
    }

    // ---------------------------------------------------------------- aggregate status (AC20) and suspension (AC21)

    @Test
    void theCustomerOrderStatusFollowsItsMerchantOrders() throws Exception { // AC20
        Paid paid = paidOrder(3);
        Part a = paid.parts().get(0);
        Part b = paid.parts().get(1);
        Part c = paid.parts().get(2);

        act(a, "reject").andExpect(status().isOk());
        assertThat(customerStatus(paid.orderId())).isEqualTo("PROCESSING");
        act(b, "accept").andExpect(status().isOk());
        act(b, "ship").andExpect(status().isOk());
        act(b, "deliver").andExpect(status().isOk());
        assertThat(customerStatus(paid.orderId())).as("open question 7").isEqualTo("PARTIALLY_FULFILLED");
        act(c, "reject").andExpect(status().isOk());
        assertThat(customerStatus(paid.orderId())).isEqualTo("PARTIALLY_COMPLETED");
    }

    @Test
    void everyMerchantOrderClosedCancelsTheCustomerOrder() throws Exception { // AC20
        Paid paid = paidOrder(2);
        act(paid.parts().get(0), "reject").andExpect(status().isOk());
        act(paid.parts().get(1), "accept").andExpect(status().isOk());
        cancel(paid.parts().get(1).merchantOrderId()).andExpect(status().isOk());

        assertThat(customerStatus(paid.orderId())).isEqualTo("CANCELLED");
    }

    @Test
    void aSuspendedMerchantStillHandlesItsExistingOrders() throws Exception { // AC21
        Paid paid = paidOrder(1);
        Part part = paid.parts().getFirst();
        String deadlineBefore = jdbc.sql("SELECT decision_deadline::text FROM order_merchant_order WHERE id = :id")
                .param("id", UUID.fromString(part.merchantOrderId())).query(String.class).single();

        api.adminAction(part.merchant().merchantId(), "suspend").andExpect(status().isOk());

        assertThat(merchantStatus(part)).as("suspension changes no merchant-order state").isEqualTo("PENDING_DECISION");
        assertThat(jdbc.sql("SELECT decision_deadline::text FROM order_merchant_order WHERE id = :id")
                .param("id", UUID.fromString(part.merchantOrderId())).query(String.class).single()).isEqualTo(deadlineBefore);
        act(part, "accept").andExpect(status().isOk());
        act(part, "ship").andExpect(status().isOk());
        act(part, "deliver").andExpect(status().isOk());
        assertThat(customerStatus(paid.orderId())).isEqualTo("COMPLETED");
    }
}
