package com.merchantcommerce.platform.paymentsim;

import java.util.UUID;

import com.merchantcommerce.platform.payment.api.PaymentGateway;

import org.springframework.stereotype.Component;

/** The simulated provider behind the {@link PaymentGateway} port. */
@Component
class PaymentSimulator implements PaymentGateway {

    private final SimulatorStore store;

    PaymentSimulator(SimulatorStore store) {
        this.store = store;
    }

    @Override
    public void charge(UUID attemptId, long amountPaise, String cardNumber) {
        Scenario scenario = store.charge(attemptId, amountPaise, Scenario.forCard(cardNumber));
        if (scenario == Scenario.TIMEOUT) {
            // Thrown AFTER the provider committed the capture: exactly the dangerous case where the
            // money moved but the caller never heard about it.
            throw new ProviderTimeoutException("Simulated provider timeout for attempt " + attemptId);
        }
    }

    @Override
    public ProviderStatus status(UUID attemptId) {
        return store.status(attemptId).map(ProviderStatus::valueOf).orElse(ProviderStatus.NOT_FOUND);
    }
}
