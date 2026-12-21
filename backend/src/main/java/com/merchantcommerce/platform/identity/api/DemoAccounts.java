package com.merchantcommerce.platform.identity.api;

/**
 * The shared public demo accounts that anyone can sign in to from the login page. Other modules ask
 * this before letting such an account change something every visitor would see.
 */
public interface DemoAccounts {

    boolean isDemoAccount(AuthenticatedUser user);
}
