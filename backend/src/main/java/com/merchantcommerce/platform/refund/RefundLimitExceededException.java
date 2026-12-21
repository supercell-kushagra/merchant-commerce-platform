package com.merchantcommerce.platform.refund;

/** PRD AC19: an over-limit refund is rejected explicitly, never silently reduced. Answered with 422. */
class RefundLimitExceededException extends RuntimeException {

    RefundLimitExceededException(String message) {
        super(message);
    }
}
