package com.merchantcommerce.platform.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

/**
 * PRD AC6, AC7, AC8, AC24: an unpaid checkout expires after its window and gives its stock back exactly
 * once; a failed payment opens a retry window; a running or UNKNOWN payment never expires.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class OrderExpiryIntegrationTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    OrderExpiryService expiry;

    @Autowired
    WebhookSecret secret;

    TestApi api;
    StockQueries stock;
    Payments payments;

    @BeforeEach
    void setUp() {
        api = new TestApi(mvc);
        stock = new StockQueries(jdbc);
        payments = new Payments(mvc, jdbc, secret);
    }

    private String pay(Placed placed, String card) throws Exception {
        return JsonPath.read(payments.pay(placed.customer(), placed.orderId(), TestApi.newKey(), card)
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(), "$.attemptId");
    }

    private record Placed(Cookie customer, String orderId, String product) {
    }

    private Placed placeOrder(int quantity) throws Exception {
        MerchantAccount merchant = api.activeMerchant();
        String product = api.stockedProduct(merchant, 10_000, 5);
        Cookie customer = api.customer();
        String body = api.checkout(customer, TestApi.newKey(), new Line(product, quantity, 10_000))
                .andReturn().getResponse().getContentAsString();
        return new Placed(customer, JsonPath.read(body, "$.orderId"), product);
    }

    /** Moves the payment deadline into the past instead of waiting 15 minutes. */
    private void makeDue(String orderId) {
        jdbc.sql("UPDATE order_customer_order SET expires_at = now() - interval '1 second' WHERE id = :id")
                .param("id", UUID.fromString(orderId)).update();
    }

    private long releaseMovements(String productId) {
        return jdbc.sql("SELECT count(*) FROM inventory_movement WHERE product_id = :id AND kind = 'RELEASE'")
                .param("id", UUID.fromString(productId)).query(Long.class).single();
    }

    @Test
    void anOrderThatIsNotDueYetIsLeftAlone() throws Exception {
        Placed placed = placeOrder(2);

        assertThat(expiry.expire(UUID.fromString(placed.orderId()))).isFalse();
        assertThat(stock.of(placed.product()).reserved()).isEqualTo(2);
    }

    @Test
    void aDueOrderExpiresAndReleasesItsStockOnce() throws Exception {
        Placed placed = placeOrder(2);
        makeDue(placed.orderId());

        assertThat(expiry.dueOrderIds(1000)).contains(UUID.fromString(placed.orderId()));
        assertThat(expiry.expire(UUID.fromString(placed.orderId()))).isTrue();
        assertThat(expiry.expire(UUID.fromString(placed.orderId()))).as("second run does nothing").isFalse();

        assertThat(stock.of(placed.product()).reserved()).isZero();
        assertThat(stock.of(placed.product()).available()).isEqualTo(5);
        assertThat(releaseMovements(placed.product())).isEqualTo(1);
        mvc.perform(get("/api/orders/{id}", placed.orderId()).cookie(placed.customer()))
                .andExpect(jsonPath("$.status").value("EXPIRED"))
                .andExpect(jsonPath("$.merchantOrders[0].status").value("EXPIRED"));
    }

    @Test
    void fiveServersExpiringTheSameOrderAtOnceReleaseStockExactlyOnce() throws Exception {
        Placed placed = placeOrder(3);
        makeDue(placed.orderId());

        List<Concurrently.Outcome<Boolean>> outcomes =
                Concurrently.run(5, () -> expiry.expire(UUID.fromString(placed.orderId())));

        assertThat(outcomes).allMatch(Concurrently.Outcome::succeeded);
        assertThat(outcomes.stream().filter(Concurrently.Outcome::value)).as("exactly one winner").hasSize(1);
        assertThat(stock.of(placed.product()).reserved()).isZero();
        assertThat(releaseMovements(placed.product())).isEqualTo(1);
    }

    @Test
    void aRetryWindowThatClosesWithoutARetryExpiresTheOrder() throws Exception { // AC7
        Placed placed = placeOrder(2);
        payments.deliverWebhooks(pay(placed, Payments.DECLINE));
        UUID orderId = UUID.fromString(placed.orderId());

        assertThat(expiry.expire(orderId)).as("window still open").isFalse();
        makeDue(placed.orderId());
        assertThat(expiry.expire(orderId)).isTrue();

        mvc.perform(get("/api/orders/{id}", placed.orderId()).cookie(placed.customer()))
                .andExpect(jsonPath("$.status").value("EXPIRED"));
        payments.pay(placed.customer(), placed.orderId(), TestApi.newKey(), Payments.SUCCESS)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ORDER_EXPIRED"));
        assertThat(stock.of(placed.product()).reserved()).isZero();
    }

    @Test
    void aCaptureForAnExpiredOrderIsRefundedAndConsumesNothing() throws Exception { // AC24
        Placed placed = placeOrder(2);
        String attemptId = pay(placed, Payments.DECLINE);
        payments.deliverWebhooks(attemptId);
        makeDue(placed.orderId());
        expiry.expire(UUID.fromString(placed.orderId()));

        payments.event("evt_" + UUID.randomUUID(), attemptId, "payment.captured").andExpect(status().isOk());

        assertThat(payments.count("SELECT count(*) FROM refund_obligation WHERE payment_attempt_id = :id", attemptId)).isEqualTo(1);
        assertThat(payments.count("SELECT count(*) FROM payment_alert WHERE payment_attempt_id = :id", attemptId)).isEqualTo(1);
        assertThat(stock.of(placed.product()).onHand()).isEqualTo(5);
        assertThat(stock.of(placed.product()).reserved()).isZero();
        mvc.perform(get("/api/orders/{id}", placed.orderId()).cookie(placed.customer()))
                .andExpect(jsonPath("$.status").value("EXPIRED"))
                .andExpect(jsonPath("$.merchantOrders[0].status").value("EXPIRED"));
    }

    @Test
    void aRetryStartedBeforeTheWindowClosesPreventsExpiry() throws Exception { // AC7
        Placed placed = placeOrder(2);
        payments.deliverWebhooks(pay(placed, Payments.DECLINE));
        pay(placed, Payments.NO_RESPONSE); // retry running, not finished

        assertThat(expiry.dueOrderIds(1000)).doesNotContain(UUID.fromString(placed.orderId()));
        assertThat(expiry.expire(UUID.fromString(placed.orderId()))).isFalse();
        assertThat(stock.of(placed.product()).reserved()).isEqualTo(2);
    }

    @Test
    void anUnknownPaymentNeverExpiresAndTheDatabaseRefusesADeadlineForIt() throws Exception { // AC8
        Placed placed = placeOrder(2);
        pay(placed, Payments.TIMEOUT);

        assertThat(expiry.dueOrderIds(1000)).doesNotContain(UUID.fromString(placed.orderId()));
        assertThat(expiry.expire(UUID.fromString(placed.orderId()))).isFalse();
        assertThat(stock.of(placed.product()).reserved()).isEqualTo(2);
        // Even a bug that tried to give it a deadline is stopped by the CHECK constraint.
        assertThatThrownBy(() -> makeDue(placed.orderId())).isInstanceOf(DataIntegrityViolationException.class);
    }
}
