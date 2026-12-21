package com.merchantcommerce.platform.identity;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.merchantcommerce.platform.identity.api.AuthenticatedUser;
import com.merchantcommerce.platform.identity.api.DemoAccounts;
import com.merchantcommerce.platform.identity.api.Role;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * One-click demo sign-in. The operator names one CUSTOMER and one MERCHANT account by email
 * ({@code app.demo.*}); visitors can then sign in as them without a password. There is deliberately no
 * demo ADMIN: administrators can suspend stores and cancel orders for everyone.
 *
 * <p>An email that is not configured, has no account, or belongs to an account of another role is
 * simply not offered, so a misconfiguration can never hand out an administrator session.
 */
@Service
class DemoAccountService implements DemoAccounts {

    @ConfigurationProperties("app.demo")
    record Properties(String customerEmail, String merchantEmail) {
    }

    private final Properties properties;
    private final UserAccountService accounts;

    DemoAccountService(Properties properties, UserAccountService accounts) {
        this.properties = properties;
        this.accounts = accounts;
    }

    /** The demo account for this role, if one is configured and exists with exactly that role. */
    Optional<AuthenticatedUser> demoUser(Role role) {
        String email = switch (role) {
            case CUSTOMER -> properties.customerEmail();
            case MERCHANT -> properties.merchantEmail();
            case ADMIN -> null;
        };
        if (!StringUtils.hasText(email) || !accounts.exists(email)) {
            return Optional.empty();
        }
        return Optional.of(accounts.findAuthenticatedUser(email)).filter(user -> user.role() == role);
    }

    List<Role> availableRoles() {
        List<Role> roles = new ArrayList<>();
        for (Role role : List.of(Role.CUSTOMER, Role.MERCHANT)) {
            demoUser(role).ifPresent(user -> roles.add(role));
        }
        return roles;
    }

    @Override
    public boolean isDemoAccount(AuthenticatedUser user) {
        return matches(properties.customerEmail(), user) || matches(properties.merchantEmail(), user);
    }

    private static boolean matches(String configuredEmail, AuthenticatedUser user) {
        return StringUtils.hasText(configuredEmail)
                && UserAccountService.normalizeEmail(configuredEmail).equals(user.email());
    }
}
