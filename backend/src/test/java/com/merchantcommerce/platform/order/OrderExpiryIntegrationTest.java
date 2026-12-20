package com.merchantcommerce.platform.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

import java.util.List;
import java.util.UUID;

import com.jayway.jsonpath.JsonPath;
import com.merchantcommerce.platform.TestcontainersConfiguration;
import com.merchantcommerce.platform.support.Concurrently;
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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

/** PRD AC6: an unpaid checkout expires after its window and gives its stock back exactly once. */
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

    TestApi api;
    StockQueries stock;

    @BeforeEach
    void setUp() {
        api = new TestApi(mvc);
        stock = new StockQueries(jdbc);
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
}
