package com.merchantcommerce.platform.common.web;

/**
 * The resource does not exist, or exists but belongs to someone else. Both cases return HTTP 404
 * so that callers cannot discover other users' resources (PRD AC14).
 */
public class NotFoundException extends RuntimeException {

    public NotFoundException(String message) {
        super(message);
    }
}
