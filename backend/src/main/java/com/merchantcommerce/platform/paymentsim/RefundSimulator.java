package com.merchantcommerce.platform.paymentsim;

import java.util.UUID;

import com.merchantcommerce.platform.refund.api.RefundGateway;

import org.springframework.stereotype.Component;

/** The simulated provider's refund API, behind the {@link RefundGateway} port. */
@Component
class RefundSimulator implements RefundGateway {

    private final SimulatorStore store;

    RefundSimulator(SimulatorStore store) {
        this.store = store;
    }

    @Override
    public Result refund(UUID refundAttemptId, UUID paymentAttemptId, long amountPaise) {
        SimulatorStore.RefundOutcome outcome = store.refund(refundAttemptId, paymentAttemptId, amountPaise);
        if (outcome.timesOut()) {
            // Thrown AFTER the provider committed the refund: the money went back, but we never heard.
            throw new RefundTimeoutException("Simulated provider timeout for refund " + refundAttemptId);
        }
        return outcome.status().equals("SUCCEEDED") ? Result.success() : Result.failure(outcome.reason());
    }

    @Override
    public Status status(UUID refundAttemptId) {
        return store.refundStatus(refundAttemptId).map(Status::valueOf).orElse(Status.NOT_FOUND);
    }
}
