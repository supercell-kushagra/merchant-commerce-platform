package com.merchantcommerce.platform.payment;

import java.time.Duration;
import java.util.UUID;

import com.merchantcommerce.platform.payment.PaymentOutcomeService.Outcome;
import com.merchantcommerce.platform.payment.api.PaymentGateway;
import com.merchantcommerce.platform.payment.api.PaymentGateway.ProviderStatus;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Recovers payments whose outcome we don't know (ARCHITECTURE §7 "Crash recovery").
 * <ol>
 *   <li>An attempt still IN_PROGRESS long after it started never got its callback: it becomes UNKNOWN.</li>
 *   <li>Each UNKNOWN attempt that is due asks the provider for its authoritative status. A final answer
 *       is applied; no answer means "ask again later", with exponential backoff and jitter.</li>
 *   <li>An attempt UNKNOWN for too long is escalated to administrators. Its stock stays reserved.</li>
 * </ol>
 * Each attempt is handled in its own transactions; the provider is called with no transaction open.
 */
@Component
class PaymentReconciliationJob {

    private static final Logger log = LoggerFactory.getLogger(PaymentReconciliationJob.class);
    private static final int BATCH_SIZE = 50;

    private final PaymentOutcomeService outcomes;
    private final PaymentGateway gateway;
    private final Duration callbackTimeout;
    private final Duration escalateAfter;

    PaymentReconciliationJob(PaymentOutcomeService outcomes, PaymentGateway gateway,
                             @Value("${app.payments.callback-timeout:PT1M}") Duration callbackTimeout,
                             @Value("${app.payments.escalate-unknown-after:PT30M}") Duration escalateAfter) {
        this.outcomes = outcomes;
        this.gateway = gateway;
        this.callbackTimeout = callbackTimeout;
        this.escalateAfter = escalateAfter;
    }

    @Scheduled(fixedDelayString = "${app.payments.reconciliation-interval:PT15S}",
               initialDelayString = "${app.payments.reconciliation-initial-delay:PT20S}")
    void run() {
        for (UUID id : outcomes.staleInProgress(callbackTimeout, BATCH_SIZE)) {
            safely(id, () -> outcomes.markUnknown(id));
        }
        for (UUID id : outcomes.dueForReconciliation(BATCH_SIZE)) {
            safely(id, () -> reconcile(id));
        }
        for (UUID id : outcomes.dueForEscalation(escalateAfter, BATCH_SIZE)) {
            safely(id, () -> {
                if (outcomes.escalate(id)) {
                    log.warn("Payment attempt {} has been UNKNOWN for over {}: escalated", id, escalateAfter);
                }
            });
        }
    }

    void reconcile(UUID attemptId) {
        ProviderStatus status;
        try {
            status = gateway.status(attemptId);
        } catch (RuntimeException e) {
            log.warn("Reconciliation call failed for attempt {}; will retry", attemptId, e);
            outcomes.reconcileLater(attemptId);
            return;
        }
        switch (status) {
            case CAPTURED -> outcomes.applyReconciled(attemptId, Outcome.CAPTURED);
            // The provider never received it: authoritative proof that no payment was made (PRD).
            case FAILED, NOT_FOUND -> outcomes.applyReconciled(attemptId, Outcome.FAILED);
            case PENDING -> outcomes.reconcileLater(attemptId);
        }
    }

    private void safely(UUID attemptId, Runnable step) {
        try {
            step.run();
        } catch (RuntimeException e) {
            log.error("Reconciliation step failed for attempt {}; next run will retry", attemptId, e);
        }
    }
}
