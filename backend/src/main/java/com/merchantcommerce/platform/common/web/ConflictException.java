package com.merchantcommerce.platform.common.web;

/**
 * The request is valid but conflicts with the current state, for example a duplicate email or a
 * losing operation in a first-committed-transition-wins race. Mapped to HTTP 409.
 */
public class ConflictException extends RuntimeException {

    public ConflictException(String message) {
        super(message);
    }
}
