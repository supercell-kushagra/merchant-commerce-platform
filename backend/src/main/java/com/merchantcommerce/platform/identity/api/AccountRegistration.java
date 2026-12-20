package com.merchantcommerce.platform.identity.api;

/**
 * Lets other modules create accounts without reaching into identity internals. Used by the merchant
 * module so that a merchant application creates the login account and the store in one transaction.
 */
public interface AccountRegistration {

    /**
     * Creates a MERCHANT account. Joins the caller's transaction, so if the caller fails afterwards
     * the account is rolled back too.
     *
     * @throws com.merchantcommerce.platform.common.web.ConflictException if the email is taken
     */
    AuthenticatedUser registerMerchantAccount(String email, String rawPassword, String displayName);
}
