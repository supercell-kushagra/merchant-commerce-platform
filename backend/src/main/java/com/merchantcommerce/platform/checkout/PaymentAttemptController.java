package com.merchantcommerce.platform.checkout;

import java.util.UUID;

import com.merchantcommerce.platform.checkout.PaymentStartService.Started;
import com.merchantcommerce.platform.identity.api.AuthenticatedUser;
import com.merchantcommerce.platform.payment.api.PaymentAttempts;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** CUSTOMER role only ({@code /api/orders/**} in SecurityConfig). */
@RestController
class PaymentAttemptController {

    private final PaymentStartService starts;
    private final PaymentAttempts payments;

    PaymentAttemptController(PaymentStartService starts, PaymentAttempts payments) {
        this.starts = starts;
        this.payments = payments;
    }

    /**
     * A simulator test card. The full number is passed to the (simulated) provider in memory and never
     * stored; only the last 4 digits are kept. A real integration would never see card numbers at
     * all: the provider's own form in the browser turns them into a token.
     */
    record PaymentRequest(@NotNull @Pattern(regexp = "\\d{16}") String cardNumber) {
    }

    record AttemptResponse(String attemptId, String orderId, String status, long amountPaise) {
    }

    /**
     * Starts (or retries) payment for an order. Same Idempotency-Key + same card → the original attempt
     * (200); the provider is NOT called again for a replay. 201 for a new attempt, whose status is
     * IN_PROGRESS until the provider's webhook arrives, or UNKNOWN if the provider didn't answer.
     */
    @PostMapping("/api/orders/{orderId}/payment-attempts")
    ResponseEntity<AttemptResponse> pay(
            @PathVariable UUID orderId,
            @RequestHeader("Idempotency-Key") @Size(min = 8, max = 100) @Pattern(regexp = "[A-Za-z0-9_-]+") String idempotencyKey,
            @Valid @RequestBody PaymentRequest request,
            @AuthenticationPrincipal AuthenticatedUser user) {
        String last4 = request.cardNumber().substring(12);
        Started started = starts.start(user.id(), orderId, idempotencyKey, last4);
        String status = started.attempt().status();
        if (!started.replayed()) {
            // The intent is committed; now (outside any transaction) talk to the provider.
            status = payments.submit(started.attempt().id(), request.cardNumber());
        }
        AttemptResponse body = new AttemptResponse(started.attempt().id().toString(), orderId.toString(), status,
                started.attempt().amountPaise());
        return ResponseEntity.status(started.replayed() ? HttpStatus.OK : HttpStatus.CREATED)
                .header("Idempotent-Replayed", String.valueOf(started.replayed()))
                .body(body);
    }
}
