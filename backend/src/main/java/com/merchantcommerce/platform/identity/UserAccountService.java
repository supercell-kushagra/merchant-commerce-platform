package com.merchantcommerce.platform.identity;

import java.time.Clock;
import java.util.Locale;
import java.util.UUID;

import com.merchantcommerce.platform.common.web.ConflictException;
import com.merchantcommerce.platform.identity.api.AccountRegistration;
import com.merchantcommerce.platform.identity.api.AuthenticatedUser;
import com.merchantcommerce.platform.identity.api.Role;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates accounts and supplies credentials to Spring Security.
 *
 * <p>Emails are normalized (trimmed, lower-cased) before every lookup and insert, and the
 * database enforces uniqueness. The {@code existsByEmail} pre-check only gives a friendly error;
 * the unique index is what actually prevents two concurrent registrations with the same email.
 */
@Service
class UserAccountService implements UserDetailsService, AccountRegistration {

    private final UserAccountRepository accounts;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    UserAccountService(UserAccountRepository accounts, PasswordEncoder passwordEncoder, Clock clock) {
        this.accounts = accounts;
        this.passwordEncoder = passwordEncoder;
        this.clock = clock;
    }

    static String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    @Transactional
    AuthenticatedUser register(String email, String rawPassword, String displayName, Role role) {
        String normalized = normalizeEmail(email);
        if (accounts.existsByEmail(normalized)) {
            throw new ConflictException("An account with this email already exists");
        }
        UserAccount account = UserAccount.create(
                normalized, passwordEncoder.encode(rawPassword), displayName.trim(), role, clock.instant());
        try {
            accounts.saveAndFlush(account);
        } catch (DataIntegrityViolationException raceLost) {
            // Another request registered the same email between our check and our insert.
            throw new ConflictException("An account with this email already exists");
        }
        return account.toAuthenticatedUser();
    }

    @Override
    @Transactional
    public AuthenticatedUser registerMerchantAccount(String email, String rawPassword, String displayName) {
        return register(email, rawPassword, displayName, Role.MERCHANT);
    }

    /** The password is random and thrown away, so it never leaves this method. */
    @Override
    @Transactional
    public AuthenticatedUser registerSampleCustomer(String displayName) {
        return register("sample-" + UUID.randomUUID() + "@samples.invalid", UUID.randomUUID().toString(), displayName, Role.CUSTOMER);
    }

    @Transactional(readOnly = true)
    AuthenticatedUser findAuthenticatedUser(String email) {
        return accounts.findByEmail(normalizeEmail(email))
                .map(UserAccount::toAuthenticatedUser)
                .orElseThrow(() -> new UsernameNotFoundException("Unknown account"));
    }

    @Transactional(readOnly = true)
    boolean exists(String email) {
        return accounts.existsByEmail(normalizeEmail(email));
    }

    @Override
    @Transactional(readOnly = true)
    public UserDetails loadUserByUsername(String email) {
        UserAccount account = accounts.findByEmail(normalizeEmail(email))
                .orElseThrow(() -> new UsernameNotFoundException("Unknown account"));
        return User.withUsername(account.getEmail())
                .password(account.getPasswordHash())
                .roles(account.getRole().name())
                .build();
    }
}
