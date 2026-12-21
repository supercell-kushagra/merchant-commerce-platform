package com.merchantcommerce.platform.common.web;

/** The caller is logged in but may not do this: mapped to 403. */
public class ForbiddenException extends RuntimeException {

    public ForbiddenException(String message) {
        super(message);
    }
}
