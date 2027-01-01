package com.merchantcommerce.platform.helpdesk;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

/**
 * Connection to the separate support site. Everything is off until the operator sets it.
 *
 * @param siteUrl      the support site's public address, where "Get help" leads
 * @param serviceToken the support application's credential for {@code /api/internal/support/**}
 * @param samples      whether the support application may create sample customers for its demo and tests
 */
@ConfigurationProperties("app.helpdesk")
record HelpdeskProperties(String siteUrl, String serviceToken, boolean samples) {

    /** Short enough to guess is a configuration mistake, so the application refuses to start with it. */
    private static final int MIN_TOKEN_LENGTH = 32;

    HelpdeskProperties {
        if (StringUtils.hasText(serviceToken) && serviceToken.length() < MIN_TOKEN_LENGTH) {
            throw new IllegalArgumentException("app.helpdesk.service-token must have at least " + MIN_TOKEN_LENGTH + " characters");
        }
        siteUrl = siteUrl == null ? "" : siteUrl.replaceAll("/+$", "");
    }

    boolean serviceEnabled() {
        return StringUtils.hasText(serviceToken);
    }

    /** The button needs both: an address to go to, and a support application that can redeem the pass. */
    boolean siteEnabled() {
        return StringUtils.hasText(siteUrl) && serviceEnabled();
    }
}
