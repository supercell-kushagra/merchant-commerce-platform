package com.merchantcommerce.platform.inventory;

import java.sql.Timestamp;
import java.sql.Types;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

import com.merchantcommerce.platform.common.web.NotFoundException;
import com.merchantcommerce.platform.inventory.api.InsufficientStockException;
import com.merchantcommerce.platform.inventory.api.StockLedger;
import com.merchantcommerce.platform.inventory.api.StockLevel;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class StockService implements StockLedger {

    private final StockRepository stocks;
    private final JdbcClient jdbc;
    private final Clock clock;

    StockService(StockRepository stocks, JdbcClient jdbc, Clock clock) {
        this.stocks = stocks;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void openStock(UUID productId, UUID merchantId) {
        stocks.save(Stock.open(productId, merchantId, clock.instant()));
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, StockLevel> levels(Collection<UUID> productIds) {
        if (productIds.isEmpty()) {
            return Map.of();
        }
        return stocks.findByProductIdIn(productIds).stream()
                .collect(Collectors.toMap(Stock::getId, Stock::level));
    }

    /**
     * A merchant changes the on-hand count of its own product. One transaction: lock the stock row,
     * check ownership, apply the change, and append a movement record. A product of another merchant
     * is reported as not found, so merchants cannot discover each other's products.
     */
    @Transactional
    StockLevel adjust(UUID productId, UUID merchantId, UUID actorUserId, int delta, String reason) {
        Stock stock = stocks.findForUpdate(productId)
                .filter(s -> s.getMerchantId().equals(merchantId))
                .orElseThrow(() -> new NotFoundException("Product not found"));
        Instant now = clock.instant();
        stock.adjust(delta, now);
        stocks.flush();
        recordMovement(productId, "ADJUSTMENT", delta, 0, reason, actorUserId, now);
        return stock.level();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void reserve(UUID customerOrderId, Map<UUID, Integer> quantities) {
        reserveAll(customerOrderId, null, quantities);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void reserveForAttempt(UUID customerOrderId, UUID paymentAttemptId, Map<UUID, Integer> quantities) {
        reserveAll(customerOrderId, paymentAttemptId, quantities);
    }

    /**
     * All-or-nothing reservation (PRD AC2, AC3, AC5).
     *
     * <p>Rows are locked one by one in ascending product ID order. Every checkout and retry uses the
     * same order, so two of them that share products can never wait for each other in a circle
     * (deadlock): whoever gets the lowest shared product first, goes first.
     *
     * <p>If any product is short, the exception propagates and the caller's whole transaction rolls
     * back, so locks are released and no partial reservation is left behind.
     */
    private void reserveAll(UUID customerOrderId, UUID paymentAttemptId, Map<UUID, Integer> quantities) {
        Map<UUID, Integer> inLockOrder = new TreeMap<>(quantities);
        List<Stock> locked = new ArrayList<>();
        List<UUID> shortages = new ArrayList<>();
        for (Map.Entry<UUID, Integer> entry : inLockOrder.entrySet()) {
            Optional<Stock> stock = stocks.findForUpdate(entry.getKey());
            if (stock.isEmpty() || !stock.get().canReserve(entry.getValue())) {
                shortages.add(entry.getKey());
            } else {
                locked.add(stock.get());
            }
        }
        if (!shortages.isEmpty()) {
            throw new InsufficientStockException(shortages);
        }

        Instant now = clock.instant();
        for (Stock stock : locked) {
            stock.reserve(inLockOrder.get(stock.getId()), now);
        }
        stocks.flush();

        UUID reservationId = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO inventory_reservation (id, customer_order_id, payment_attempt_id, status, created_at)
                VALUES (:id, :orderId, :attemptId, 'ACTIVE', :now)
                """)
            .param("id", reservationId).param("orderId", customerOrderId)
            .param("attemptId", paymentAttemptId, Types.OTHER).param("now", Timestamp.from(now))
            .update();
        for (Map.Entry<UUID, Integer> entry : inLockOrder.entrySet()) {
            jdbc.sql("INSERT INTO inventory_reservation_line (reservation_id, product_id, quantity) VALUES (:r, :p, :q)")
                .param("r", reservationId).param("p", entry.getKey()).param("q", entry.getValue())
                .update();
            recordMovement(entry.getKey(), "RESERVE", 0, entry.getValue(), "Reserved for order " + customerOrderId, null, now);
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean assignToAttempt(UUID customerOrderId, UUID paymentAttemptId) {
        return jdbc.sql("""
                UPDATE inventory_reservation SET payment_attempt_id = :attemptId
                WHERE customer_order_id = :orderId AND status = 'ACTIVE' AND payment_attempt_id IS NULL
                """)
            .param("attemptId", paymentAttemptId).param("orderId", customerOrderId)
            .update() == 1;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean consumeForAttempt(UUID paymentAttemptId) {
        return lockActive("payment_attempt_id", paymentAttemptId)
                .map(id -> close(id, "CONSUMED", "Sold, payment attempt " + paymentAttemptId))
                .orElse(false);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean releaseForAttempt(UUID paymentAttemptId) {
        return lockActive("payment_attempt_id", paymentAttemptId)
                .map(id -> close(id, "RELEASED", "Released, payment attempt " + paymentAttemptId))
                .orElse(false);
    }

    /**
     * Exactly-once release (PRD AC6). The reservation row is locked first; a second caller (a retried
     * job, a second server) waits, then sees it is no longer ACTIVE and does nothing.
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean release(UUID customerOrderId) {
        return lockActive("customer_order_id", customerOrderId)
                .map(id -> close(id, "RELEASED", "Released for order " + customerOrderId))
                .orElse(false);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean returnStock(UUID merchantOrderId, Map<UUID, Integer> quantities, UUID actorUserId, String reason) {
        Instant now = clock.instant();
        int claimed = jdbc.sql("INSERT INTO inventory_return (merchant_order_id, created_at) VALUES (:id, :now) ON CONFLICT DO NOTHING")
                .param("id", merchantOrderId).param("now", Timestamp.from(now))
                .update();
        if (claimed == 0) {
            return false;
        }
        Map<UUID, Integer> inLockOrder = new TreeMap<>(quantities);
        for (Map.Entry<UUID, Integer> line : inLockOrder.entrySet()) {
            Stock stock = stocks.findForUpdate(line.getKey())
                    .orElseThrow(() -> new IllegalStateException("Stock row missing for product " + line.getKey()));
            stock.adjust(line.getValue(), now);
        }
        stocks.flush();
        for (Map.Entry<UUID, Integer> line : inLockOrder.entrySet()) {
            recordMovement(line.getKey(), "RETURN", line.getValue(), 0, reason, actorUserId, now);
        }
        return true;
    }

    /** {@code column} is one of two fixed names above, never user input. */
    private Optional<UUID> lockActive(String column, UUID value) {
        return jdbc.sql("SELECT id FROM inventory_reservation WHERE " + column + " = :value AND status = 'ACTIVE' FOR UPDATE")
            .param("value", value)
            .query(UUID.class).optional();
    }

    /** Ends a locked ACTIVE reservation: stock rows in ascending product order, then the reservation. */
    private boolean close(UUID reservationId, String outcome, String reason) {
        Map<UUID, Integer> lines = new TreeMap<>();
        jdbc.sql("SELECT product_id, quantity FROM inventory_reservation_line WHERE reservation_id = :r")
            .param("r", reservationId)
            .query((rs, i) -> lines.put(rs.getObject("product_id", UUID.class), rs.getInt("quantity")))
            .list();

        Instant now = clock.instant();
        boolean consume = outcome.equals("CONSUMED");
        for (Map.Entry<UUID, Integer> line : lines.entrySet()) {
            Stock stock = stocks.findForUpdate(line.getKey())
                    .orElseThrow(() -> new IllegalStateException("Stock row missing for reserved product " + line.getKey()));
            if (consume) {
                stock.consume(line.getValue(), now);
            } else {
                stock.unreserve(line.getValue(), now);
            }
        }
        stocks.flush();
        jdbc.sql("UPDATE inventory_reservation SET status = :status, closed_at = :now WHERE id = :id")
            .param("status", outcome).param("now", Timestamp.from(now)).param("id", reservationId)
            .update();
        for (Map.Entry<UUID, Integer> line : lines.entrySet()) {
            int quantity = line.getValue();
            recordMovement(line.getKey(), consume ? "CONSUME" : "RELEASE", consume ? -quantity : 0, -quantity, reason, null, now);
        }
        return true;
    }

    private void recordMovement(UUID productId, String kind, int onHandDelta, int reservedDelta,
                                String reason, UUID actorUserId, Instant now) {
        jdbc.sql("""
                INSERT INTO inventory_movement (id, product_id, kind, on_hand_delta, reserved_delta, reason, actor_user_id, created_at)
                VALUES (:id, :productId, :kind, :onHandDelta, :reservedDelta, :reason, :actor, :createdAt)
                """)
            .param("id", UUID.randomUUID())
            .param("productId", productId)
            .param("kind", kind)
            .param("onHandDelta", onHandDelta)
            .param("reservedDelta", reservedDelta)
            .param("reason", reason)
            .param("actor", actorUserId)
            .param("createdAt", Timestamp.from(now))
            .update();
    }
}
