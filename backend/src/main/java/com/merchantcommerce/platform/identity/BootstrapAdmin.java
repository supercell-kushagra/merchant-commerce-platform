package com.merchantcommerce.platform.identity;

import com.merchantcommerce.platform.common.web.ConflictException;
import com.merchantcommerce.platform.identity.api.Role;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Creates the first ADMIN account from environment variables, because there is no other way to
 * create an administrator. Runs on every start and does nothing if the account already exists or
 * the variables are not set. The password is never logged.
 */
@Component
class BootstrapAdmin implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(BootstrapAdmin.class);

    @ConfigurationProperties("app.bootstrap-admin")
    record Properties(String email, String password) {
    }

    private final Properties properties;
    private final UserAccountService accounts;

    BootstrapAdmin(Properties properties, UserAccountService accounts) {
        this.properties = properties;
        this.accounts = accounts;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!StringUtils.hasText(properties.email()) || !StringUtils.hasText(properties.password())) {
            return;
        }
        if (accounts.exists(properties.email())) {
            return;
        }
        try {
            accounts.register(properties.email(), properties.password(), "Administrator", Role.ADMIN);
            log.info("Bootstrap administrator account created");
        } catch (ConflictException alreadyCreated) {
            // Another instance created it at the same time; nothing to do.
        }
    }
}
