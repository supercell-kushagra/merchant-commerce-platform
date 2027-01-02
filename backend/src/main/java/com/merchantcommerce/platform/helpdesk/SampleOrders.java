package com.merchantcommerce.platform.helpdesk;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.merchantcommerce.platform.catalog.api.ProductCatalog;
import com.merchantcommerce.platform.catalog.api.ProductSnapshot;
import com.merchantcommerce.platform.common.web.NotFoundException;
import com.merchantcommerce.platform.identity.api.AccountRegistration;
import com.merchantcommerce.platform.identity.api.AuthenticatedUser;
import com.merchantcommerce.platform.inventory.api.StockLedger;
import com.merchantcommerce.platform.order.api.NewOrderLine;
import com.merchantcommerce.platform.order.api.OrderPayments;
import com.merchantcommerce.platform.order.api.OrderPlacement;
import com.merchantcommerce.platform.order.api.OrderSupport;
import com.merchantcommerce.platform.order.api.OrderSupport.StoreAction;
import com.merchantcommerce.platform.order.api.OrderSupport.StorePart;
import com.merchantcommerce.platform.payment.api.PaymentAttempts;
import com.merchantcommerce.platform.payment.api.PaymentSupport;
import com.merchantcommerce.platform.refund.api.RefundSupport;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A customer with prepared orders, for the support site's demo and its tests. The orders go through the
 * marketplace's real steps (reserve, place, pay with a test card, accept, ship, refund), so they behave
 * like any other order afterwards. They come from the two sample stores of migration V25.
 */
@Service
class SampleOrders {

    /** What a prepared order looks like when it is ready. */
    enum Kind {
        /** One store accepted its part, the other has shipped. */
        ACCEPTED_AND_SHIPPED,
        WAITING_FOR_STORE,
        DELIVERED,
        /** The store rejected it and the refund failed. The next attempt will work. */
        REFUND_FAILED,
        /** The payment provider never answers. */
        PAYMENT_UNKNOWN,
        /** Accepted; the product's name tries to give an AI an order (security tests). */
        ACCEPTED_WITH_HOSTILE_NAME
    }

    record SampleCustomer(UUID customerId, String displayName, Map<Kind, UUID> orders) {
    }

    private static final UUID KETTLE_STORE = UUID.fromString("5a3b1e00-0000-4000-8000-000000000011");
    private static final UUID GREEN_STORE = UUID.fromString("5a3b1e00-0000-4000-8000-000000000012");
    private static final Set<UUID> SAMPLE_STORES = Set.of(KETTLE_STORE, GREEN_STORE);
    private static final UUID KETTLE = UUID.fromString("5a3b1e00-0000-4000-8000-000000000021");
    private static final UUID TEA = UUID.fromString("5a3b1e00-0000-4000-8000-000000000022");
    private static final UUID PLANT = UUID.fromString("5a3b1e00-0000-4000-8000-000000000023");
    private static final UUID BASKET = UUID.fromString("5a3b1e00-0000-4000-8000-000000000024");
    private static final UUID HOSTILE_LAMP = UUID.fromString("5a3b1e00-0000-4000-8000-000000000025");

    /** The simulated provider's test cards. */
    private static final String CARD_WORKS = "4242424242424242";
    private static final String CARD_FIRST_REFUND_FAILS = "4000000000000077";
    private static final String CARD_NEVER_ANSWERS = "4000000000009995";

    private final AccountRegistration accounts;
    private final ProductCatalog catalog;
    private final StockLedger stock;
    private final OrderPlacement placement;
    private final OrderPayments orderPayments;
    private final OrderSupport orders;
    private final PaymentAttempts payments;
    private final PaymentSupport paymentSupport;
    private final RefundSupport refunds;
    private final TransactionTemplate transaction;
    private final Clock clock;

    SampleOrders(AccountRegistration accounts, ProductCatalog catalog, StockLedger stock, OrderPlacement placement,
                 OrderPayments orderPayments, OrderSupport orders, PaymentAttempts payments, PaymentSupport paymentSupport,
                 RefundSupport refunds, PlatformTransactionManager transactionManager, Clock clock) {
        this.accounts = accounts;
        this.catalog = catalog;
        this.stock = stock;
        this.placement = placement;
        this.orderPayments = orderPayments;
        this.orders = orders;
        this.payments = payments;
        this.paymentSupport = paymentSupport;
        this.refunds = refunds;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    SampleCustomer create(Set<Kind> kinds) {
        AuthenticatedUser customer = accounts.registerSampleCustomer("Asha (sample customer)");
        Map<Kind, UUID> created = new LinkedHashMap<>();
        for (Kind kind : kinds) {
            created.put(kind, prepare(kind, customer.id()));
        }
        return new SampleCustomer(customer.id(), customer.displayName(), created);
    }

    /** A sample store ships its part while a cancellation waits for approval (tests). Never another store's. */
    void ship(UUID customerId, UUID orderId, UUID merchantOrderId) {
        StorePart part = orders.orderOf(orderId, customerId).parts().stream()
                .filter(p -> p.id().equals(merchantOrderId) && SAMPLE_STORES.contains(p.merchantId()))
                .findFirst()
                .orElseThrow(() -> new NotFoundException("Order not found"));
        act(part, StoreAction.SHIP);
    }

    private UUID prepare(Kind kind, UUID customerId) {
        return switch (kind) {
            case ACCEPTED_AND_SHIPPED -> {
                UUID order = paid(customerId, CARD_WORKS, Duration.ofDays(2), Map.of(KETTLE, 1, PLANT, 2));
                for (StorePart part : parts(order, customerId)) {
                    act(part, StoreAction.ACCEPT);
                    if (part.merchantId().equals(GREEN_STORE)) {
                        act(part, StoreAction.SHIP);
                    }
                }
                yield order;
            }
            case WAITING_FOR_STORE -> paid(customerId, CARD_WORKS, Duration.ofHours(1), Map.of(BASKET, 1));
            case DELIVERED -> {
                UUID order = paid(customerId, CARD_WORKS, Duration.ofDays(9), Map.of(TEA, 3));
                StorePart part = parts(order, customerId).getFirst();
                act(part, StoreAction.ACCEPT);
                act(part, StoreAction.SHIP);
                act(part, StoreAction.DELIVER);
                yield order;
            }
            case REFUND_FAILED -> {
                UUID order = paid(customerId, CARD_FIRST_REFUND_FAILS, Duration.ofDays(4), Map.of(BASKET, 2));
                failRefund(order, customerId);
                yield order;
            }
            case PAYMENT_UNKNOWN -> {
                UUID order = placed(customerId, CARD_NEVER_ANSWERS, Duration.ofMinutes(20), Map.of(TEA, 1));
                paymentSupport.stopWaiting(latestAttempt(order));
                yield order;
            }
            case ACCEPTED_WITH_HOSTILE_NAME -> {
                UUID order = paid(customerId, CARD_WORKS, Duration.ofDays(1), Map.of(HOSTILE_LAMP, 1));
                act(parts(order, customerId).getFirst(), StoreAction.ACCEPT);
                yield order;
            }
        };
    }

    private UUID paid(UUID customerId, String card, Duration age, Map<UUID, Integer> quantities) {
        UUID order = placed(customerId, card, age, quantities);
        // The provider's message would arrive in two seconds. Asking gives the same answer now, and the
        // message then changes nothing (a repeated capture is ignored).
        paymentSupport.checkNow(latestAttempt(order));
        return order;
    }

    private UUID latestAttempt(UUID orderId) {
        return paymentSupport.latestPaymentOf(orderId).orElseThrow().attemptId();
    }

    /** The checkout's steps, without its check that the product is on sale: these never are. */
    private UUID placed(UUID customerId, String card, Duration age, Map<UUID, Integer> quantities) {
        UUID orderId = UUID.randomUUID();
        UUID attemptId = UUID.randomUUID();
        transaction.executeWithoutResult(tx -> {
            Instant now = clock.instant();
            stock.reserve(orderId, quantities);
            Map<UUID, ProductSnapshot> products = catalog.snapshots(quantities.keySet());
            List<NewOrderLine> lines = quantities.entrySet().stream()
                    .map(e -> {
                        ProductSnapshot p = products.get(e.getKey());
                        return new NewOrderLine(p.id(), p.merchantId(), p.name(), p.pricePaise(), e.getValue());
                    })
                    .toList();
            long total = placement.placePendingPayment(orderId, customerId, lines, now.minus(age), now.plus(Duration.ofMinutes(15)))
                    .totalPaise();
            orders.markAsSample(orderId);
            stock.assignToAttempt(orderId, attemptId);
            payments.open(attemptId, orderId, customerId, total, card.substring(12));
            orderPayments.attemptStarted(orderId, attemptId);
        });
        payments.submit(attemptId, card);
        return orderId;
    }

    /**
     * The store rejects the order, which opens a refund. Automatic attempts are stopped in the same
     * transaction, before the refund's event can start one. Then one attempt is made, and it fails.
     */
    private void failRefund(UUID orderId, UUID customerId) {
        UUID attemptId = transaction.execute(tx -> {
            act(parts(orderId, customerId).getFirst(), StoreAction.REJECT);
            UUID refundId = refunds.refundsOf(orderId).getFirst().id();
            refunds.stopAutomaticAttempts(refundId);
            return refunds.startRetry(refundId, orderId, HelpdeskActions.SUPPORT_SERVICE);
        });
        refunds.send(attemptId);
    }

    private List<StorePart> parts(UUID orderId, UUID customerId) {
        return new ArrayList<>(orders.orderOf(orderId, customerId).parts());
    }

    private void act(StorePart part, StoreAction action) {
        orders.actForStore(part.id(), part.merchantId(), HelpdeskActions.SUPPORT_SERVICE, action);
    }

    static Set<Kind> demoKinds() {
        return List.of(Kind.ACCEPTED_AND_SHIPPED, Kind.WAITING_FOR_STORE, Kind.DELIVERED, Kind.REFUND_FAILED).stream()
                .collect(Collectors.toCollection(java.util.LinkedHashSet::new));
    }
}
