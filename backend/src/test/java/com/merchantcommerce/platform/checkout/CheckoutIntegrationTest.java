package com.merchantcommerce.platform.checkout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.merchantcommerce.platform.TestcontainersConfiguration;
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

/** Checkout through the real HTTP layer. Comments name the PRD acceptance criterion each test proves. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class CheckoutIntegrationTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    TestApi api;
    StockQueries stock;

    @BeforeEach
    void setUp() {
        api = new TestApi(mvc);
        stock = new StockQueries(jdbc);
    }

    private String orderIdOf(org.springframework.test.web.servlet.ResultActions result) throws Exception {
        return JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$.orderId");
    }

    @Test
    void oneCustomerOrderWithOneMerchantOrderPerMerchant() throws Exception { // AC1
        MerchantAccount a = api.activeMerchant();
        MerchantAccount b = api.activeMerchant();
        String shoes = api.stockedProduct(a, 400_000, 5);
        String socks = api.stockedProduct(a, 50_000, 5);
        String bottle = api.stockedProduct(b, 75_000, 5);
        Cookie customer = api.customer();
        api.setCartQuantity(customer, shoes, 1);
        api.setCartQuantity(customer, bottle, 1);

        String orderId = orderIdOf(api.checkout(customer, TestApi.newKey(),
                        new Line(shoes, 1, 400_000), new Line(socks, 2, 50_000), new Line(bottle, 1, 75_000))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "false"))
                .andExpect(jsonPath("$.status").value("PENDING_PAYMENT"))
                .andExpect(jsonPath("$.totalPaise").value(575_000)));

        mvc.perform(get("/api/orders/{id}", orderId).cookie(customer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.merchantOrders.length()").value(2))
                .andExpect(jsonPath("$.merchantOrders[?(@.merchantId == '%s')].subtotalPaise".formatted(a.merchantId())).value(500_000))
                .andExpect(jsonPath("$.merchantOrders[?(@.merchantId == '%s')].lines.length()".formatted(a.merchantId())).value(2))
                .andExpect(jsonPath("$.merchantOrders[?(@.merchantId == '%s')].subtotalPaise".formatted(b.merchantId())).value(75_000))
                .andExpect(jsonPath("$.merchantOrders[0].status").value("UNFUNDED"));

        assertThat(stock.of(socks).reserved()).isEqualTo(2);
        assertThat(stock.of(socks).available()).isEqualTo(3);
        mvc.perform(get("/api/cart").cookie(customer)).andExpect(jsonPath("$.groups.length()").value(0));
    }

    @Test
    void ifAnyItemIsShortNothingIsReserved() throws Exception { // AC2
        MerchantAccount merchant = api.activeMerchant();
        String plenty = api.stockedProduct(merchant, 10_000, 5);
        String scarce = api.stockedProduct(merchant, 20_000, 1);
        Cookie customer = api.customer();
        String key = TestApi.newKey();

        api.checkout(customer, key, new Line(plenty, 2, 10_000), new Line(scarce, 2, 20_000))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OUT_OF_STOCK"))
                .andExpect(jsonPath("$.productIds[0]").value(scarce));

        assertThat(stock.of(plenty).reserved()).isZero();
        assertThat(stock.of(scarce).reserved()).isZero();
        mvc.perform(get("/api/orders").cookie(customer)).andExpect(jsonPath("$.length()").value(0));

        // The failed attempt left no trace, so the same key works once stock arrives.
        api.adjustStock(merchant.session(), scarce, 1);
        api.checkout(customer, key, new Line(plenty, 2, 10_000), new Line(scarce, 2, 20_000))
                .andExpect(status().isCreated());
    }

    @Test
    void aChangedPriceStopsCheckoutUntilTheCustomerReviewsIt() throws Exception { // AC13
        MerchantAccount merchant = api.activeMerchant();
        String product = api.stockedProduct(merchant, 100_000, 5);
        Cookie customer = api.customer();
        api.updateProduct(merchant.session(), product, "Now cheaper", 90_000, true);

        api.checkout(customer, TestApi.newKey(), new Line(product, 1, 100_000))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PRICE_CHANGED"))
                .andExpect(jsonPath("$.priceChanges[0].displayedPricePaise").value(100_000))
                .andExpect(jsonPath("$.priceChanges[0].currentPricePaise").value(90_000));
        assertThat(stock.of(product).reserved()).isZero();

        // A client that sends a made-up low price is rejected the same way: the client never sets the price.
        api.checkout(customer, TestApi.newKey(), new Line(product, 1, 1)).andExpect(status().isConflict());

        api.checkout(customer, TestApi.newKey(), new Line(product, 1, 90_000))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.totalPaise").value(90_000));
    }

    @Test
    void theSameKeyReturnsTheOriginalOrderAndADifferentRequestIsRejected() throws Exception { // AC12
        MerchantAccount merchant = api.activeMerchant();
        String product = api.stockedProduct(merchant, 10_000, 10);
        Cookie customer = api.customer();
        String key = TestApi.newKey();

        String first = orderIdOf(api.checkout(customer, key, new Line(product, 2, 10_000)).andExpect(status().isCreated()));
        String replay = orderIdOf(api.checkout(customer, key, new Line(product, 2, 10_000))
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotent-Replayed", "true")));
        assertThat(replay).isEqualTo(first);
        assertThat(stock.of(product).reserved()).as("reserved only once").isEqualTo(2);

        api.checkout(customer, key, new Line(product, 3, 10_000))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));

        // Keys are per user: another customer using the same key gets their own, separate order.
        Cookie other = api.customer();
        String othersOrder = orderIdOf(api.checkout(other, key, new Line(product, 2, 10_000)).andExpect(status().isCreated()));
        assertThat(othersOrder).isNotEqualTo(first);
        mvc.perform(get("/api/orders/{id}", first).cookie(other)).andExpect(status().isNotFound());
    }

    @Test
    void productsOfASuspendedMerchantCannotBeCheckedOut() throws Exception { // AC21
        MerchantAccount merchant = api.activeMerchant();
        String product = api.stockedProduct(merchant, 10_000, 5);
        api.adminAction(merchant.merchantId(), "suspend");

        api.checkout(api.customer(), TestApi.newKey(), new Line(product, 1, 10_000))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PRODUCT_UNAVAILABLE"));
        assertThat(stock.of(product).reserved()).isZero();
    }

    @Test
    void invalidRequestsAreRejected() throws Exception {
        MerchantAccount merchant = api.activeMerchant();
        String product = api.stockedProduct(merchant, 10_000, 5);
        Cookie customer = api.customer();

        api.checkout(customer, null, new Line(product, 1, 10_000)).andExpect(status().isBadRequest());
        api.checkout(customer, "short", new Line(product, 1, 10_000)).andExpect(status().isBadRequest());
        api.checkout(customer, TestApi.newKey(), new Line(product, 11, 10_000)).andExpect(status().isBadRequest());
        api.checkout(customer, TestApi.newKey(), new Line(product, 1, 10_000), new Line(product, 1, 10_000))
                .andExpect(status().isBadRequest());
        api.checkout(customer, TestApi.newKey()).andExpect(status().isBadRequest());
    }

    @Test
    void onlyCustomersCanCheckOut() throws Exception {
        MerchantAccount merchant = api.activeMerchant();
        String product = api.stockedProduct(merchant, 10_000, 5);
        api.checkout(merchant.session(), TestApi.newKey(), new Line(product, 1, 10_000)).andExpect(status().isForbidden());
        api.checkout(api.admin(), TestApi.newKey(), new Line(product, 1, 10_000)).andExpect(status().isForbidden());
    }
}
