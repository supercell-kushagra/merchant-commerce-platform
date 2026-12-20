package com.merchantcommerce.platform.checkout;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import com.merchantcommerce.platform.TestcontainersConfiguration;
import com.merchantcommerce.platform.checkout.CheckoutService.RequestedLine;
import com.merchantcommerce.platform.checkout.CheckoutService.Result;
import com.merchantcommerce.platform.support.Concurrently;
import com.merchantcommerce.platform.support.Concurrently.Outcome;
import com.merchantcommerce.platform.support.StockQueries;
import com.merchantcommerce.platform.support.TestApi;
import com.merchantcommerce.platform.support.TestApi.MerchantAccount;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

/** Many checkouts at the same instant, straight into the service (each thread = one HTTP request). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class CheckoutConcurrencyIntegrationTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    CheckoutService checkout;

    TestApi api;
    StockQueries stock;

    @BeforeEach
    void setUp() {
        api = new TestApi(mvc);
        stock = new StockQueries(jdbc);
    }

    private static RequestedLine line(String productId, int quantity, long price) {
        return new RequestedLine(UUID.fromString(productId), quantity, price);
    }

    @Test
    void tenCustomersRaceForThreeUnitsAndExactlyThreeWin() throws Exception { // AC3
        MerchantAccount merchant = api.activeMerchant();
        String product = api.stockedProduct(merchant, 10_000, 3);

        List<Outcome<Result>> outcomes = Concurrently.run(10, () ->
                checkout.checkout(UUID.randomUUID(), TestApi.newKey(), List.of(line(product, 1, 10_000))));

        assertThat(outcomes.stream().filter(Outcome::succeeded)).hasSize(3);
        assertThat(outcomes.stream().filter(o -> !o.succeeded()))
                .hasSize(7)
                .allSatisfy(o -> assertThat(((CheckoutRejectedException) o.error()).reason())
                        .isEqualTo(CheckoutRejectedException.Reason.OUT_OF_STOCK));
        assertThat(stock.of(product).reserved()).isEqualTo(3);
        assertThat(stock.of(product).available()).isZero();
    }

    @Test
    void theSameRequestSentEightTimesAtOnceCreatesOneOrder() throws Exception { // AC12 under concurrency
        MerchantAccount merchant = api.activeMerchant();
        String product = api.stockedProduct(merchant, 10_000, 50);
        UUID customer = UUID.randomUUID();
        String key = TestApi.newKey();

        List<Outcome<Result>> outcomes = Concurrently.run(8, () ->
                checkout.checkout(customer, key, List.of(line(product, 2, 10_000))));

        assertThat(outcomes).allMatch(Outcome::succeeded);
        assertThat(outcomes.stream().map(o -> o.value().order().id()).distinct()).hasSize(1);
        assertThat(outcomes.stream().filter(o -> !o.value().replayed())).hasSize(1);
        assertThat(stock.of(product).reserved()).as("reserved exactly once").isEqualTo(2);
    }

    @Test
    void oppositeProductOrderInBasketsNeverDeadlocks() throws Exception {
        MerchantAccount merchant = api.activeMerchant();
        String first = api.stockedProduct(merchant, 10_000, 100);
        String second = api.stockedProduct(merchant, 20_000, 100);
        AtomicInteger turn = new AtomicInteger();

        // Half the baskets list [first, second], the other half [second, first]. Without a fixed lock
        // order, two such checkouts can each hold one row and wait forever for the other's.
        List<Outcome<Result>> outcomes = Concurrently.run(20, () -> {
            List<RequestedLine> basket = turn.getAndIncrement() % 2 == 0
                    ? List.of(line(first, 1, 10_000), line(second, 1, 20_000))
                    : List.of(line(second, 1, 20_000), line(first, 1, 10_000));
            return checkout.checkout(UUID.randomUUID(), TestApi.newKey(), basket);
        });

        assertThat(outcomes).allMatch(Outcome::succeeded);
        assertThat(stock.of(first).reserved()).isEqualTo(20);
        assertThat(stock.of(second).reserved()).isEqualTo(20);
    }
}
