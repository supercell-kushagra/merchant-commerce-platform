package com.merchantcommerce.platform.refund;

import java.time.Duration;
import java.util.UUID;

import com.merchantcommerce.platform.refund.RefundAttemptService.Started;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Pays obligations back and recovers refunds whose outcome we don't know (ARCHITECTURE §7).
 * <ol>
 *   <li>An attempt still IN_PROGRESS long after it started (the process may have died mid-call) becomes UNKNOWN.</li>
 *   <li>Every outstanding obligation that is due gets an attempt: new ones at once, failed ones after
 *       exponential backoff with jitter, until {@code app.refunds.max-attempts} failures escalate it.</li>
 *   <li>Each UNKNOWN attempt that is due asks the provider; if the provider never got it, it is resent.</li>
 *   <li>An attempt UNKNOWN for too long escalates its obligation. Checking continues.</li>
 * </ol>
 * Once Kafka arrives, a new obligation will trigger an attempt immediately; this sweep stays as the
 * safety net. Each obligation is handled in its own transactions, so one failure doesn't stop the rest.
 */
@Component
class RefundJob {

    private static final Logger log = LoggerFactory.getLogger(RefundJob.class);
    private static final int BATCH_SIZE = 50;

    private final RefundAttemptService attempts;
    private final RefundExecutor executor;
    private final Duration inProgressTimeout;
    private final Duration escalateUnknownAfter;

    RefundJob(RefundAttemptService attempts, RefundExecutor executor,
              @Value("${app.refunds.in-progress-timeout:PT1M}") Duration inProgressTimeout,
              @Value("${app.refunds.escalate-unknown-after:PT30M}") Duration escalateUnknownAfter) {
        this.attempts = attempts;
        this.executor = executor;
        this.inProgressTimeout = inProgressTimeout;
        this.escalateUnknownAfter = escalateUnknownAfter;
    }

    @Scheduled(fixedDelayString = "${app.refunds.interval:PT15S}", initialDelayString = "${app.refunds.initial-delay:PT20S}")
    void run() {
        for (UUID id : attempts.staleInProgress(inProgressTimeout, BATCH_SIZE)) {
            safely(id, () -> attempts.markUnknown(id));
        }
        for (UUID id : attempts.dueObligations(BATCH_SIZE)) {
            safely(id, () -> payBack(id));
        }
        for (Started attempt : attempts.dueForCheck(BATCH_SIZE)) {
            safely(attempt.attemptId(), () -> executor.reconcile(attempt));
        }
        for (UUID id : attempts.dueForUnknownEscalation(escalateUnknownAfter, BATCH_SIZE)) {
            safely(id, () -> {
                if (attempts.escalateIfStillUnknown(id)) {
                    log.warn("Refund obligation {} has had an UNKNOWN attempt for over {}: escalated", id, escalateUnknownAfter);
                }
            });
        }
    }

    void payBack(UUID obligationId) {
        try {
            attempts.startIfDue(obligationId).ifPresent(executor::send);
        } catch (RefundLimitExceededException e) {
            // Should be impossible: obligations are sized to their limits. Stop and tell a human.
            log.error("Refund obligation {} would exceed its payment's refund limit: escalated. {}", obligationId, e.getMessage());
            attempts.escalateNow(obligationId);
        }
    }

    private void safely(UUID id, Runnable step) {
        try {
            step.run();
        } catch (RuntimeException e) {
            log.error("Refund step failed for {}; next run will retry", id, e);
        }
    }
}
