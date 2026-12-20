package com.merchantcommerce.platform.paymentsim;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;

import com.merchantcommerce.platform.payment.api.WebhookSecret;
import com.merchantcommerce.platform.payment.api.WebhookSignature;
import com.merchantcommerce.platform.paymentsim.SimulatorStore.Delivery;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Sends the simulator's webhooks over real HTTP to the platform's webhook endpoint, signed like a
 * real provider's, so the platform's signature check, security chain and inbox are all exercised.
 */
@Component
class SimulatorWebhookSender {

    private static final Logger log = LoggerFactory.getLogger(SimulatorWebhookSender.class);

    private final SimulatorStore store;
    private final WebhookSecret secret;
    private final Clock clock;
    private final URI callbackUrl;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    SimulatorWebhookSender(SimulatorStore store, WebhookSecret secret, Clock clock,
                           @Value("${app.payments.simulator.callback-url:http://localhost:${server.port:8080}/api/webhooks/payment-simulator}") String callbackUrl) {
        this.store = store;
        this.secret = secret;
        this.clock = clock;
        this.callbackUrl = URI.create(callbackUrl);
    }

    @Scheduled(fixedDelayString = "${app.payments.simulator.delivery-interval:PT1S}",
               initialDelayString = "${app.payments.simulator.delivery-initial-delay:PT5S}")
    void deliverDue() {
        for (Delivery delivery : store.dueDeliveries(20)) {
            if (send(delivery.body())) {
                store.delivered(delivery.id());
            } else {
                store.retryLater(delivery.id(), delivery.tries());
            }
        }
    }

    private boolean send(String body) {
        HttpRequest request = HttpRequest.newBuilder(callbackUrl)
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .header(WebhookSignature.HEADER, WebhookSignature.header(secret.value(), clock.instant().getEpochSecond(), body))
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        try {
            int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            if (status / 100 != 2) {
                log.warn("Payment webhook answered {}; will retry", status);
            }
            return status / 100 == 2;
        } catch (java.io.IOException e) {
            log.warn("Payment webhook could not be delivered ({}); will retry", e.getMessage());
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
