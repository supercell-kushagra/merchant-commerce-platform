package com.merchantcommerce.platform.payment;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

import com.merchantcommerce.platform.payment.PaymentOutcomeService.Outcome;
import com.merchantcommerce.platform.payment.api.WebhookSecret;
import com.merchantcommerce.platform.payment.api.WebhookSignature;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Provider callbacks. No login and no CSRF token (the provider has neither): the signature is the
 * authentication, checked over the RAW body before anything is parsed or stored (ARCHITECTURE §8).
 * Answers 2xx for anything we have safely recorded, including duplicates, so the provider stops
 * resending; 401 for a bad signature or an old timestamp, so nothing forged or replayed is stored.
 */
@RestController
class PaymentWebhookController {

    private static final Logger log = LoggerFactory.getLogger(PaymentWebhookController.class);
    /** How old a signed timestamp may be: blocks replaying a captured webhook later. */
    private static final Duration TOLERANCE = Duration.ofMinutes(5);

    record ProviderEvent(String eventId, UUID attemptId, String type) {
    }

    private final PaymentOutcomeService outcomes;
    private final WebhookSecret secret;
    private final JsonMapper json;
    private final Clock clock;

    PaymentWebhookController(PaymentOutcomeService outcomes, WebhookSecret secret, JsonMapper json, Clock clock) {
        this.outcomes = outcomes;
        this.secret = secret;
        this.json = json;
        this.clock = clock;
    }

    @PostMapping("/api/webhooks/payment-simulator")
    ResponseEntity<?> receive(@RequestHeader(value = WebhookSignature.HEADER, required = false) String signature,
                              @RequestBody String body) {
        long signedAt = WebhookSignature.verify(secret.value(), signature, body);
        long age = clock.instant().getEpochSecond() - signedAt;
        if (signedAt < 0 || Math.abs(age) > TOLERANCE.toSeconds()) {
            log.warn("Rejected payment webhook: invalid signature or timestamp");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, "Invalid webhook signature"));
        }
        ProviderEvent event;
        try {
            event = json.readValue(body, ProviderEvent.class);
        } catch (JacksonException e) {
            return badRequest("Malformed event");
        }
        Outcome outcome = switch (event.type() == null ? "" : event.type()) {
            case "payment.captured" -> Outcome.CAPTURED;
            case "payment.failed" -> Outcome.FAILED;
            default -> null;
        };
        if (event.eventId() == null || event.eventId().isBlank() || event.eventId().length() > 100
                || event.attemptId() == null || outcome == null) {
            return badRequest("Unsupported event");
        }
        boolean applied = outcomes.recordWebhook(event.eventId(), event.attemptId(), outcome, body);
        if (!applied) {
            log.info("Duplicate payment webhook {} ignored", event.eventId());
        }
        return ResponseEntity.ok().build();
    }

    private static ResponseEntity<ProblemDetail> badRequest(String detail) {
        return ResponseEntity.badRequest().body(ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail));
    }
}
