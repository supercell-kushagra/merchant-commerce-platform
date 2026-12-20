package com.merchantcommerce.platform.checkout;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.merchantcommerce.platform.checkout.CheckoutRejectedException.Reason;
import com.merchantcommerce.platform.checkout.IdempotencyKeys.Scope;
import com.merchantcommerce.platform.inventory.api.InsufficientStockException;
import com.merchantcommerce.platform.inventory.api.StockLedger;
import com.merchantcommerce.platform.order.api.OrderPayments;
import com.merchantcommerce.platform.order.api.PaymentGate;
import com.merchantcommerce.platform.payment.api.PaymentAttempts;
import com.merchantcommerce.platform.payment.api.PaymentAttempts.AttemptView;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transaction T2 in ARCHITECTURE §5: start the first payment attempt, or retry after a definitive
 * failure. This is step 1 of "commit intent → call provider → commit outcome": it only RECORDS the
 * attempt. The provider is called after this transaction commits (see the controller).
 */
@Service
class PaymentStartService {

    record Started(AttemptView attempt, boolean replayed) {
    }

    private final IdempotencyKeys keys;
    private final OrderPayments orders;
    private final StockLedger stock;
    private final PaymentAttempts payments;
    private final Clock clock;

    PaymentStartService(IdempotencyKeys keys, OrderPayments orders, StockLedger stock, PaymentAttempts payments, Clock clock) {
        this.keys = keys;
        this.orders = orders;
        this.stock = stock;
        this.payments = payments;
        this.clock = clock;
    }

    @Transactional
    Started start(UUID customerUserId, UUID orderId, String idempotencyKey, String cardLast4) {
        Instant now = clock.instant();
        UUID attemptId = UUID.randomUUID();

        // 1. Idempotency (PRD AC23). The card's last 4 digits are part of the fingerprint, so the same key
        //    with a different card is rejected instead of silently returning the first attempt.
        Optional<UUID> earlier = keys.claim(Scope.PAYMENT_ATTEMPT, customerUserId, idempotencyKey,
                IdempotencyKeys.sha256(orderId + ":" + cardLast4), attemptId, now);
        if (earlier.isPresent()) {
            return new Started(payments.view(earlier.get(), customerUserId), true);
        }

        // 2. Lock the customer order: attempt start, expiry and the funding decision all queue on this
        //    row, so the first committed one wins (PRD AC24). Then decide on what we read UNDER the lock.
        PaymentGate order = orders.lockForPayment(orderId, customerUserId);
        if (order.status().equals("PROCESSING")) {
            throw reject(Reason.ALREADY_PAID, "This order is already paid");
        }
        if (order.status().equals("EXPIRED") || (order.expiresAt() != null && !order.expiresAt().isAfter(now))) {
            throw reject(Reason.ORDER_EXPIRED, "This order has expired. Please check out again.");
        }
        if (order.attemptRunning()) {
            throw reject(Reason.PAYMENT_IN_PROGRESS, "A payment for this order is still being processed");
        }

        // 3. Stock. First attempt: the checkout's reservation now backs this attempt. Retry: the old
        //    reservation was released when the payment failed, so reserve everything again from the
        //    checkout's snapshot, all or nothing (PRD AC5). If that fails, no attempt is created.
        if (order.isRetry()) {
            try {
                stock.reserveForAttempt(orderId, attemptId, order.quantities());
            } catch (InsufficientStockException e) {
                throw new CheckoutRejectedException(Reason.OUT_OF_STOCK,
                        "Some items sold out after your payment failed, so this order can't be retried. Please check out again.",
                        e.productIds().stream().map(UUID::toString).toList(), List.of());
            }
        } else if (!stock.assignToAttempt(orderId, attemptId)) {
            throw new IllegalStateException("Unpaid order " + orderId + " has no active reservation");
        }

        // 4. Record the attempt, and tell the order an attempt is running (no expiry while it runs).
        payments.open(attemptId, orderId, customerUserId, order.totalPaise(), cardLast4);
        orders.attemptStarted(orderId, attemptId);
        return new Started(new AttemptView(attemptId, orderId, "IN_PROGRESS", order.totalPaise()), false);
    }

    private static CheckoutRejectedException reject(Reason reason, String message) {
        return new CheckoutRejectedException(reason, message, List.of(), List.of());
    }
}
