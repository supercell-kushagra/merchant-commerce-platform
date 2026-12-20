package com.merchantcommerce.platform.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import com.merchantcommerce.platform.TestcontainersConfiguration;
import com.merchantcommerce.platform.common.web.ConflictException;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Many requests changing the same product's stock at the same moment. Without the row lock, two
 * transactions could both read on_hand = 5, both write 6, and one restock would be lost.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class StockConcurrencyIntegrationTest {

    private static final int THREADS = 20;

    @Autowired
    StockService stockService;

    @Autowired
    TransactionTemplate transaction;

    @Autowired
    JdbcClient jdbc;

    private final UUID merchantId = UUID.randomUUID();
    private final UUID actor = UUID.randomUUID();

    private UUID newProductWithStock(int initial) {
        UUID productId = UUID.randomUUID();
        transaction.executeWithoutResult(status -> stockService.openStock(productId, merchantId));
        if (initial > 0) {
            stockService.adjust(productId, merchantId, actor, initial, "initial stock");
        }
        return productId;
    }

    private int onHand(UUID productId) {
        return stockService.levels(List.of(productId)).get(productId).onHand();
    }

    /** Starts all tasks at the same instant and returns how many succeeded and how many lost with 409. */
    private int[] runConcurrently(int count, Callable<Object> task) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Object>> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(count)) {
            for (int i = 0; i < count; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return task.call();
                }));
            }
            start.countDown();
            int succeeded = 0;
            int conflicts = 0;
            for (Future<Object> result : results) {
                try {
                    result.get();
                    succeeded++;
                } catch (java.util.concurrent.ExecutionException e) {
                    if (!(e.getCause() instanceof ConflictException)) {
                        throw e;
                    }
                    conflicts++;
                }
            }
            return new int[] {succeeded, conflicts};
        }
    }

    @Test
    void concurrentRestocksAreAllCounted() throws Exception {
        UUID productId = newProductWithStock(0);

        int[] outcome = runConcurrently(THREADS, () -> stockService.adjust(productId, merchantId, actor, 1, "restock"));

        assertThat(outcome[0]).isEqualTo(THREADS);
        assertThat(onHand(productId)).isEqualTo(THREADS);
        long movements = jdbc.sql("SELECT count(*) FROM inventory_movement WHERE product_id = :id")
                .param("id", productId).query(Long.class).single();
        assertThat(movements).isEqualTo(THREADS);
    }

    @Test
    void concurrentRemovalsStopExactlyAtZero() throws Exception {
        UUID productId = newProductWithStock(5);

        int[] outcome = runConcurrently(THREADS, () -> stockService.adjust(productId, merchantId, actor, -1, "damaged"));

        assertThat(outcome[0]).as("successful removals").isEqualTo(5);
        assertThat(outcome[1]).as("rejected removals").isEqualTo(THREADS - 5);
        assertThat(onHand(productId)).isZero();
    }

    @Test
    void theDatabaseRejectsReservedAboveOnHandEvenIfApplicationCodeIsWrong() {
        UUID productId = newProductWithStock(3);

        assertThatThrownBy(() -> jdbc.sql("UPDATE inventory_stock SET reserved = 4 WHERE product_id = :id")
                        .param("id", productId).update())
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.sql("UPDATE inventory_stock SET on_hand = -1, reserved = 0 WHERE product_id = :id")
                        .param("id", productId).update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
