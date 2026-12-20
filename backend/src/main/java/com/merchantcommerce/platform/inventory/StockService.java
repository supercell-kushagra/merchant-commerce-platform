package com.merchantcommerce.platform.inventory;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import com.merchantcommerce.platform.common.web.NotFoundException;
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
        jdbc.sql("""
                INSERT INTO inventory_movement (id, product_id, kind, on_hand_delta, reserved_delta, reason, actor_user_id, created_at)
                VALUES (:id, :productId, 'ADJUSTMENT', :delta, 0, :reason, :actor, :createdAt)
                """)
            .param("id", UUID.randomUUID())
            .param("productId", productId)
            .param("delta", delta)
            .param("reason", reason)
            .param("actor", actorUserId)
            .param("createdAt", Timestamp.from(now))
            .update();
        return stock.level();
    }
}
