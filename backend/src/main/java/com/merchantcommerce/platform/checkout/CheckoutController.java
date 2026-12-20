package com.merchantcommerce.platform.checkout;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import com.merchantcommerce.platform.checkout.CheckoutService.RequestedLine;
import com.merchantcommerce.platform.checkout.CheckoutService.Result;
import com.merchantcommerce.platform.identity.api.AuthenticatedUser;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** CUSTOMER role only (SecurityConfig). */
@RestController
class CheckoutController {

    private final CheckoutService checkoutService;

    CheckoutController(CheckoutService checkoutService) {
        this.checkoutService = checkoutService;
    }

    record LineRequest(
            @NotNull UUID productId,
            @NotNull @Min(1) @Max(10) Integer quantity,
            /* The price the customer saw. Compared with the real price, never charged. */
            @NotNull @Min(1) Long unitPricePaise) {
    }

    record CheckoutRequest(@NotEmpty @Size(max = 20) List<@Valid @NotNull LineRequest> lines) {
    }

    record CheckoutResponse(String orderId, String status, long totalPaise, Instant expiresAt) {
    }

    /**
     * The client generates one Idempotency-Key per "Place order" intent and re-sends the SAME key if it
     * retries (e.g. after a timeout). Same key + same body returns the original order (200 instead of
     * 201), so a retried click can never create a second order.
     */
    @PostMapping("/api/checkouts")
    ResponseEntity<CheckoutResponse> checkout(
            @RequestHeader("Idempotency-Key") @Size(min = 8, max = 100) @Pattern(regexp = "[A-Za-z0-9_-]+") String idempotencyKey,
            @Valid @RequestBody CheckoutRequest request,
            @AuthenticationPrincipal AuthenticatedUser user) {
        if (new HashSet<>(request.lines().stream().map(LineRequest::productId).toList()).size() != request.lines().size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Each product may appear only once");
        }
        List<RequestedLine> lines = request.lines().stream()
                .map(l -> new RequestedLine(l.productId(), l.quantity(), l.unitPricePaise()))
                .toList();
        Result result = checkoutService.checkout(user.id(), idempotencyKey, lines);
        CheckoutResponse body = new CheckoutResponse(result.order().id().toString(), result.order().status(),
                result.order().totalPaise(), result.order().expiresAt());
        return ResponseEntity.status(result.replayed() ? HttpStatus.OK : HttpStatus.CREATED)
                .header("Idempotent-Replayed", String.valueOf(result.replayed()))
                .body(body);
    }
}
