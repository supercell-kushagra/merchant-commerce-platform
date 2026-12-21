package com.merchantcommerce.platform.refund;

import com.merchantcommerce.platform.refund.RefundAttemptService.Started;
import com.merchantcommerce.platform.refund.api.RefundGateway;
import com.merchantcommerce.platform.refund.api.RefundGateway.Result;
import com.merchantcommerce.platform.refund.api.RefundGateway.Status;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Talks to the provider between the database steps, with no transaction open (ARCHITECTURE D4): a
 * slow provider must never hold row locks. The three steps are the same as for payments: commit the
 * intent (T6), call the provider, record the outcome (T7).
 */
@Component
class RefundExecutor {

    private static final Logger log = LoggerFactory.getLogger(RefundExecutor.class);

    private final RefundAttemptService attempts;
    private final RefundGateway gateway;

    RefundExecutor(RefundAttemptService attempts, RefundGateway gateway) {
        this.attempts = attempts;
        this.gateway = gateway;
    }

    /** Sends a committed attempt to the provider. No answer → UNKNOWN, never FAILED (PRD rule 3). */
    void send(Started attempt) {
        Result result;
        try {
            result = gateway.refund(attempt.attemptId(), attempt.paymentAttemptId(), attempt.amountPaise());
        } catch (RuntimeException e) {
            log.warn("No answer from the provider for refund attempt {}: UNKNOWN until reconciled", attempt.attemptId(), e);
            attempts.markUnknown(attempt.attemptId());
            return;
        }
        attempts.recordResult(attempt.attemptId(), result);
    }

    /**
     * Asks the provider what happened to an UNKNOWN attempt. If the provider never received it, the
     * SAME attempt is sent again: same identity, so it can't be refunded twice (PRD rule 14).
     */
    void reconcile(Started attempt) {
        Status status;
        try {
            status = gateway.status(attempt.attemptId());
        } catch (RuntimeException e) {
            log.warn("Reconciliation call failed for refund attempt {}; will retry", attempt.attemptId(), e);
            attempts.checkLater(attempt.attemptId());
            return;
        }
        switch (status) {
            case SUCCEEDED -> attempts.recordResult(attempt.attemptId(), Result.success());
            case FAILED -> attempts.recordResult(attempt.attemptId(), Result.failure("The provider reports the refund failed"));
            case NOT_FOUND -> replay(attempt);
        }
    }

    private void replay(Started attempt) {
        Result result;
        try {
            result = gateway.refund(attempt.attemptId(), attempt.paymentAttemptId(), attempt.amountPaise());
        } catch (RuntimeException e) {
            log.warn("Replay of refund attempt {} got no answer either; will check again", attempt.attemptId(), e);
            attempts.checkLater(attempt.attemptId());
            return;
        }
        attempts.recordResult(attempt.attemptId(), result);
    }
}
