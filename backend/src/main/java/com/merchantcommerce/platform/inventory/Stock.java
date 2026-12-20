package com.merchantcommerce.platform.inventory;

import java.time.Instant;
import java.util.UUID;

import com.merchantcommerce.platform.common.web.ConflictException;
import com.merchantcommerce.platform.inventory.api.StockLevel;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;

import org.springframework.data.domain.Persistable;

/**
 * Stock counters for one product. The rule "on_hand never drops below reserved" is checked here for a
 * clear error message AND by a database CHECK constraint as the final guarantee.
 */
@Entity
@Table(name = "inventory_stock")
class Stock implements Persistable<UUID> {

    @Id
    @Column(name = "product_id")
    private UUID productId;

    @Column(name = "merchant_id", nullable = false)
    private UUID merchantId;

    @Column(name = "on_hand", nullable = false)
    private int onHand;

    @Column(nullable = false)
    private int reserved;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Transient
    private boolean isNew;

    protected Stock() {
        // for JPA
    }

    static Stock open(UUID productId, UUID merchantId, Instant now) {
        Stock stock = new Stock();
        stock.productId = productId;
        stock.merchantId = merchantId;
        stock.onHand = 0;
        stock.reserved = 0;
        stock.updatedAt = now;
        stock.isNew = true;
        return stock;
    }

    /** Restock (positive delta) or correction (negative delta). Never below what is reserved for buyers. */
    void adjust(int delta, Instant now) {
        long newOnHand = (long) onHand + delta;
        if (newOnHand < reserved) {
            throw new ConflictException("Stock cannot go below the " + reserved
                    + " units reserved for customers (on hand: " + onHand + ", change: " + delta + ")");
        }
        if (newOnHand > Integer.MAX_VALUE) {
            throw new ConflictException("Stock level too large");
        }
        onHand = (int) newOnHand;
        updatedAt = now;
    }

    boolean canReserve(int quantity) {
        return onHand - reserved >= quantity;
    }

    void reserve(int quantity, Instant now) {
        if (!canReserve(quantity)) {
            throw new IllegalStateException("Reserving more than is available; callers must check canReserve first");
        }
        reserved += quantity;
        updatedAt = now;
    }

    void unreserve(int quantity, Instant now) {
        if (quantity > reserved) {
            throw new IllegalStateException("Releasing more than is reserved for product " + productId);
        }
        reserved -= quantity;
        updatedAt = now;
    }

    /** A funding capture: the reserved units leave the shelf for good (PRD AC4). */
    void consume(int quantity, Instant now) {
        if (quantity > reserved) {
            throw new IllegalStateException("Consuming more than is reserved for product " + productId);
        }
        reserved -= quantity;
        onHand -= quantity;
        updatedAt = now;
    }

    StockLevel level() {
        return new StockLevel(onHand, reserved);
    }

    @Override
    public UUID getId() {
        return productId;
    }

    @Override
    public boolean isNew() {
        return isNew;
    }

    UUID getMerchantId() {
        return merchantId;
    }
}
