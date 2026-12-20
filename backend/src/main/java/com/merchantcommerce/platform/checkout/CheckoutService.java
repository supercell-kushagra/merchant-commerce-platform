package com.merchantcommerce.platform.checkout;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

import com.merchantcommerce.platform.cart.api.CustomerCart;
import com.merchantcommerce.platform.catalog.api.ProductCatalog;
import com.merchantcommerce.platform.catalog.api.ProductSnapshot;
import com.merchantcommerce.platform.checkout.CheckoutRejectedException.PriceChange;
import com.merchantcommerce.platform.checkout.CheckoutRejectedException.Reason;
import com.merchantcommerce.platform.inventory.api.InsufficientStockException;
import com.merchantcommerce.platform.inventory.api.StockLedger;
import com.merchantcommerce.platform.order.api.NewOrderLine;
import com.merchantcommerce.platform.order.api.OrderPlacement;
import com.merchantcommerce.platform.order.api.OrderSummary;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transaction T1 in ARCHITECTURE §5: claim the idempotency key, price on the server, reserve every
 * item, create the order, and clear the purchased items from the cart. All in ONE database
 * transaction: either all of it happens, or none of it does.
 *
 * <p>Checkout coordinates other modules but owns no business state of its own (only the key table).
 */
@Service
class CheckoutService {

    /** One line as the client saw it: the displayed price is only compared, never charged. */
    record RequestedLine(UUID productId, int quantity, long displayedUnitPricePaise) {
    }

    /** {@code replayed} is true when this is the stored result of an earlier identical request. */
    record Result(OrderSummary order, boolean replayed) {
    }

    private final JdbcClient jdbc;
    private final ProductCatalog catalog;
    private final StockLedger stock;
    private final OrderPlacement orders;
    private final CustomerCart cart;
    private final Clock clock;
    private final Duration paymentWindow;

    CheckoutService(JdbcClient jdbc, ProductCatalog catalog, StockLedger stock, OrderPlacement orders,
                    CustomerCart cart, Clock clock,
                    @Value("${app.checkout.payment-window:PT15M}") Duration paymentWindow) {
        this.jdbc = jdbc;
        this.catalog = catalog;
        this.stock = stock;
        this.orders = orders;
        this.cart = cart;
        this.clock = clock;
        this.paymentWindow = paymentWindow;
    }

    @Transactional
    Result checkout(UUID customerUserId, String idempotencyKey, List<RequestedLine> lines) {
        String requestHash = hash(lines);
        UUID orderId = UUID.randomUUID();
        Instant now = clock.instant();

        // 1. Claim the key. If another request with the same key is still running, PostgreSQL makes this
        //    INSERT wait until that transaction finishes. Then: it committed -> we replay its result; it
        //    rolled back -> the key is free again and we proceed.
        Optional<UUID> earlierOrder = claimKey(customerUserId, idempotencyKey, requestHash, orderId, now);
        if (earlierOrder.isPresent()) {
            return new Result(orders.summaryOf(earlierOrder.get(), customerUserId), true);
        }

        // 2. Authoritative prices and availability come from the catalogue, never from the client.
        Map<UUID, ProductSnapshot> products = catalog.snapshots(lines.stream().map(RequestedLine::productId).toList());
        List<String> unavailable = lines.stream()
                .filter(l -> !products.containsKey(l.productId()) || !products.get(l.productId()).purchasable())
                .map(l -> l.productId().toString())
                .toList();
        if (!unavailable.isEmpty()) {
            throw new CheckoutRejectedException(Reason.PRODUCT_UNAVAILABLE,
                    "Some products are no longer available", unavailable, List.of());
        }

        // 3. PRD AC13: if what the customer saw differs from today's price, stop and let them review.
        List<PriceChange> changes = lines.stream()
                .filter(l -> products.get(l.productId()).pricePaise() != l.displayedUnitPricePaise())
                .map(l -> new PriceChange(l.productId().toString(), l.displayedUnitPricePaise(),
                        products.get(l.productId()).pricePaise()))
                .toList();
        if (!changes.isEmpty()) {
            throw new CheckoutRejectedException(Reason.PRICE_CHANGED,
                    "Prices changed since you viewed your cart. Please review and place the order again.",
                    changes.stream().map(PriceChange::productId).toList(), changes);
        }

        // 4. Reserve everything or nothing (PRD AC2, AC3).
        Map<UUID, Integer> quantities = lines.stream()
                .collect(Collectors.toMap(RequestedLine::productId, RequestedLine::quantity));
        try {
            stock.reserve(orderId, quantities);
        } catch (InsufficientStockException e) {
            throw new CheckoutRejectedException(Reason.OUT_OF_STOCK, "Not enough stock for some products",
                    e.productIds().stream().map(UUID::toString).toList(), List.of());
        }

        // 5. The order keeps its own price snapshot; later price changes never alter it.
        List<NewOrderLine> orderLines = lines.stream()
                .map(l -> {
                    ProductSnapshot p = products.get(l.productId());
                    return new NewOrderLine(p.id(), p.merchantId(), p.name(), p.pricePaise(), l.quantity());
                })
                .toList();
        OrderSummary order = orders.placePendingPayment(orderId, customerUserId, orderLines, now, now.plus(paymentWindow));

        // 6. Purchased items leave the cart in the same transaction.
        cart.removeProducts(customerUserId, quantities.keySet());
        return new Result(order, false);
    }

    /** @return the earlier order if this key was already used with the same request */
    private Optional<UUID> claimKey(UUID customerUserId, String key, String requestHash, UUID orderId, Instant now) {
        int inserted = jdbc.sql("""
                INSERT INTO checkout_idempotency_key (customer_user_id, idempotency_key, request_hash, customer_order_id, created_at)
                VALUES (:user, :key, :hash, :orderId, :now)
                ON CONFLICT (customer_user_id, idempotency_key) DO NOTHING
                """)
            .param("user", customerUserId).param("key", key).param("hash", requestHash)
            .param("orderId", orderId).param("now", Timestamp.from(now))
            .update();
        if (inserted == 1) {
            return Optional.empty();
        }
        record Earlier(String hash, UUID orderId) {
        }
        Earlier earlier = jdbc.sql("""
                SELECT request_hash, customer_order_id FROM checkout_idempotency_key
                WHERE customer_user_id = :user AND idempotency_key = :key
                """)
            .param("user", customerUserId).param("key", key)
            .query((rs, i) -> new Earlier(rs.getString("request_hash"), rs.getObject("customer_order_id", UUID.class)))
            .single();
        if (!earlier.hash().equals(requestHash)) {
            throw new IdempotencyKeyReusedException();
        }
        return Optional.of(earlier.orderId());
    }

    /** Same lines in any order give the same fingerprint. */
    static String hash(List<RequestedLine> lines) {
        String canonical = lines.stream()
                .sorted(Comparator.comparing(RequestedLine::productId))
                .map(l -> l.productId() + ":" + l.quantity() + ":" + l.displayedUnitPricePaise())
                .collect(Collectors.joining(","));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available", e);
        }
    }

    /** Same key, different request: rejected, never silently treated as a new checkout (PRD AC12). */
    static class IdempotencyKeyReusedException extends RuntimeException {
        IdempotencyKeyReusedException() {
            super("This Idempotency-Key was already used for a different checkout request");
        }
    }
}
