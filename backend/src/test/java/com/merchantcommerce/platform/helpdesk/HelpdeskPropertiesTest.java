package com.merchantcommerce.platform.helpdesk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class HelpdeskPropertiesTest {

    private static final String TOKEN = "0123456789012345678901234567890123456789";

    @Test
    void withoutSettingsEverythingIsOff() {
        HelpdeskProperties nothing = new HelpdeskProperties(null, "", false);
        assertThat(nothing.serviceEnabled()).isFalse();
        assertThat(nothing.siteEnabled()).isFalse();
        // An address alone would show a button that leads to a site nobody can sign in to.
        assertThat(new HelpdeskProperties("https://support.test", "", false).siteEnabled()).isFalse();
        assertThat(new HelpdeskProperties("https://support.test/", TOKEN, false).siteEnabled()).isTrue();
    }

    @Test
    void aShortTokenStopsTheStart() {
        assertThatThrownBy(() -> new HelpdeskProperties("", "short", false)).hasMessageContaining("at least 32");
    }

    @Test
    void aTrailingSlashInTheAddressIsRemoved() {
        assertThat(new HelpdeskProperties("https://support.test/", TOKEN, false).siteUrl()).isEqualTo("https://support.test");
    }
}
