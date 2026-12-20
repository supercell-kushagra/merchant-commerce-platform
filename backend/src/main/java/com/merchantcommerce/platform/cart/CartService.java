package com.merchantcommerce.platform.cart;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.merchantcommerce.platform.cart.api.CustomerCart;
import com.merchantcommerce.platform.catalog.api.ProductCatalog;
import com.merchantcommerce.platform.catalog.api.ProductSnapshot;
import com.merchantcommerce.platform.common.web.ConflictException;
import com.merchantcommerce.platform.common.web.NotFoundException;
import com.merchantcommerce.platform.inventory.api.StockLedger;
import com.merchantcommerce.platform.inventory.api.StockLevel;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The cart stores only product IDs and quantities. Every time it is shown, prices, names and stock
 * are read fresh, so the customer always reviews today's prices before checkout.
 */
@Service
class CartService implements CustomerCart {

    /** MVP limits for PRD open question 3. */
    static final int MAX_DISTINCT_PRODUCTS = 20;
    static final int MAX_QUANTITY = 10;

    private final JdbcClient jdbc;
    private final ProductCatalog catalog;
    private final StockLedger stock;
    private final Clock clock;

    CartService(JdbcClient jdbc, ProductCatalog catalog, StockLedger stock, Clock clock) {
        this.jdbc = jdbc;
        this.catalog = catalog;
        this.stock = stock;
        this.clock = clock;
    }

    record CartLine(ProductSnapshot product, int quantity, int available) {
        long lineTotalPaise() {
            return product.pricePaise() * quantity;
        }
    }

    record MerchantGroup(UUID merchantId, String merchantName, List<CartLine> lines) {
        long subtotalPaise() {
            return lines.stream().filter(l -> l.product().purchasable()).mapToLong(CartLine::lineTotalPaise).sum();
        }
    }

    record CartView(List<MerchantGroup> groups) {
        long totalPaise() {
            return groups.stream().mapToLong(MerchantGroup::subtotalPaise).sum();
        }
    }

    @Transactional(readOnly = true)
    CartView view(UUID customerUserId) {
        Map<UUID, Integer> quantities = new LinkedHashMap<>();
        jdbc.sql("SELECT product_id, quantity FROM cart_item WHERE customer_user_id = :u ORDER BY added_at, product_id")
            .param("u", customerUserId)
            .query((rs, i) -> quantities.put(rs.getObject("product_id", UUID.class), rs.getInt("quantity")))
            .list();

        Map<UUID, ProductSnapshot> products = catalog.snapshots(quantities.keySet());
        Map<UUID, StockLevel> levels = stock.levels(quantities.keySet());
        Map<UUID, MerchantGroup> groups = new LinkedHashMap<>();
        quantities.forEach((productId, quantity) -> {
            ProductSnapshot product = products.get(productId);
            if (product == null) {
                return; // deleted products simply disappear from the cart
            }
            groups.computeIfAbsent(product.merchantId(),
                            id -> new MerchantGroup(id, product.merchantName(), new ArrayList<>()))
                    .lines()
                    .add(new CartLine(product, quantity, levels.getOrDefault(productId, StockLevel.NONE).available()));
        });
        return new CartView(List.copyOf(groups.values()));
    }

    /** Sets the quantity of one product (adds it if new). Only purchasable products can be added. */
    @Transactional
    void setQuantity(UUID customerUserId, UUID productId, int quantity) {
        ProductSnapshot product = catalog.snapshots(List.of(productId)).get(productId);
        if (product == null || !product.purchasable()) {
            throw new NotFoundException("Product not found");
        }
        long distinct = jdbc.sql("SELECT count(*) FROM cart_item WHERE customer_user_id = :u AND product_id <> :p")
                .param("u", customerUserId).param("p", productId)
                .query(Long.class).single();
        if (distinct >= MAX_DISTINCT_PRODUCTS) {
            throw new ConflictException("A cart can hold at most " + MAX_DISTINCT_PRODUCTS + " different products");
        }
        jdbc.sql("""
                INSERT INTO cart_item (customer_user_id, product_id, quantity, added_at)
                VALUES (:u, :p, :q, :now)
                ON CONFLICT (customer_user_id, product_id) DO UPDATE SET quantity = EXCLUDED.quantity
                """)
            .param("u", customerUserId).param("p", productId).param("q", quantity)
            .param("now", Timestamp.from(clock.instant()))
            .update();
    }

    @Transactional
    void remove(UUID customerUserId, UUID productId) {
        removeProducts(customerUserId, List.of(productId));
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void removeProducts(UUID customerUserId, Collection<UUID> productIds) {
        if (productIds.isEmpty()) {
            return;
        }
        jdbc.sql("DELETE FROM cart_item WHERE customer_user_id = :u AND product_id IN (:ids)")
            .param("u", customerUserId).param("ids", productIds)
            .update();
    }
}
