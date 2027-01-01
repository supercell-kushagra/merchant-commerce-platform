package com.merchantcommerce.platform.helpdesk;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

import com.merchantcommerce.platform.common.web.ConflictException;
import com.merchantcommerce.platform.order.api.OrderSupport;
import com.merchantcommerce.platform.refund.api.RefundSupport;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The two changes the support application can make, each at most once per approval.
 *
 * <p>The approval ID goes into {@code helpdesk_action} first. If it is already there, this is a repeat
 * (the support application didn't hear our first answer) and nothing else happens. The row and the change
 * commit together: if the order can't be cancelled, the row disappears too. Two simultaneous requests with
 * the same ID queue up on the primary key, and the second finds the first one's row.
 */
@Service
class HelpdeskActions {

    /** Recorded as the actor in the audit log and the stock history. The person who approved is in helpdesk_action. */
    static final UUID SUPPORT_SERVICE = UUID.fromString("5a3b1e00-0000-4000-8000-0000000000ff");

    enum Action { CANCEL_MERCHANT_ORDER, RETRY_REFUND }

    private final JdbcClient jdbc;
    private final OrderSupport orders;
    private final RefundSupport refunds;
    private final Clock clock;

    HelpdeskActions(JdbcClient jdbc, OrderSupport orders, RefundSupport refunds, Clock clock) {
        this.jdbc = jdbc;
        this.orders = orders;
        this.refunds = refunds;
        this.clock = clock;
    }

    @Transactional
    void cancel(UUID approvalId, String approvedBy, UUID customerId, UUID merchantOrderId) {
        if (firstTime(approvalId, Action.CANCEL_MERCHANT_ORDER, merchantOrderId, customerId, approvedBy)) {
            orders.cancel(merchantOrderId, customerId, SUPPORT_SERVICE);
        }
    }

    /** @return the attempt to send to the provider once this transaction has committed; empty for a repeat */
    @Transactional
    Optional<UUID> startRefundRetry(UUID approvalId, String approvedBy, UUID customerId, UUID orderId, UUID refundId) {
        orders.orderOf(orderId, customerId); // 404 unless it is this customer's order
        if (!firstTime(approvalId, Action.RETRY_REFUND, refundId, customerId, approvedBy)) {
            return Optional.empty();
        }
        return Optional.of(refunds.startRetry(refundId, orderId, SUPPORT_SERVICE));
    }

    private boolean firstTime(UUID approvalId, Action action, UUID targetId, UUID customerId, String approvedBy) {
        int inserted = jdbc.sql("""
                INSERT INTO helpdesk_action (approval_id, action, target_id, customer_user_id, approved_by, created_at)
                VALUES (:id, :action, :target, :customer, :approvedBy, :now)
                ON CONFLICT (approval_id) DO NOTHING
                """)
            .param("id", approvalId).param("action", action.name()).param("target", targetId)
            .param("customer", customerId).param("approvedBy", approvedBy).param("now", Timestamp.from(clock.instant()))
            .update();
        if (inserted == 1) {
            return true;
        }
        boolean same = jdbc.sql("""
                SELECT count(*) FROM helpdesk_action
                WHERE approval_id = :id AND action = :action AND target_id = :target AND customer_user_id = :customer
                """)
            .param("id", approvalId).param("action", action.name()).param("target", targetId).param("customer", customerId)
            .query(Long.class).single() == 1;
        if (!same) {
            throw new ConflictException("This approval was already used for something else");
        }
        return false;
    }
}
