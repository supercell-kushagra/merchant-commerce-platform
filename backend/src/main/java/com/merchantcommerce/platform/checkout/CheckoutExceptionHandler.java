package com.merchantcommerce.platform.checkout;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Checkout refusals carry a machine-readable {@code code} and the affected products, so the frontend
 * can show the customer exactly what to fix.
 */
@RestControllerAdvice(assignableTypes = {CheckoutController.class, PaymentAttemptController.class})
class CheckoutExceptionHandler {

    @ExceptionHandler(CheckoutRejectedException.class)
    ProblemDetail rejected(CheckoutRejectedException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        problem.setProperty("code", ex.reason().name());
        problem.setProperty("productIds", ex.productIds());
        if (!ex.priceChanges().isEmpty()) {
            problem.setProperty("priceChanges", ex.priceChanges());
        }
        return problem;
    }

    /** 422: the request is well-formed, but this key belongs to a different request. */
    @ExceptionHandler(IdempotencyKeys.IdempotencyKeyReusedException.class)
    ProblemDetail keyReused(IdempotencyKeys.IdempotencyKeyReusedException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
        problem.setProperty("code", "IDEMPOTENCY_KEY_REUSED");
        return problem;
    }
}
