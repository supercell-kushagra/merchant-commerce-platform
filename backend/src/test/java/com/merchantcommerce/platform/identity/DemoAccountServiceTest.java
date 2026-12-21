package com.merchantcommerce.platform.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.UUID;

import com.merchantcommerce.platform.identity.api.AuthenticatedUser;
import com.merchantcommerce.platform.identity.api.Role;

import org.junit.jupiter.api.Test;

/** A misconfigured demo email must never hand out a session of the wrong role. */
class DemoAccountServiceTest {

    private final UserAccountService accounts = mock(UserAccountService.class);

    private AuthenticatedUser account(String email, Role role) {
        AuthenticatedUser user = new AuthenticatedUser(UUID.randomUUID(), email, "Someone", role);
        when(accounts.exists(email)).thenReturn(true);
        when(accounts.findAuthenticatedUser(email)).thenReturn(user);
        return user;
    }

    @Test
    void anAdministratorNamedAsTheDemoCustomerIsNotOffered() {
        account("boss@example.com", Role.ADMIN);
        DemoAccountService service = new DemoAccountService(
                new DemoAccountService.Properties("boss@example.com", null), accounts);

        assertThat(service.demoUser(Role.CUSTOMER)).isEmpty();
        assertThat(service.demoUser(Role.ADMIN)).isEmpty();
        assertThat(service.availableRoles()).isEmpty();
    }

    @Test
    void nothingIsOfferedWhenNotConfiguredOrTheAccountIsMissing() {
        assertThat(new DemoAccountService(new DemoAccountService.Properties("", null), accounts).availableRoles()).isEmpty();
        assertThat(new DemoAccountService(new DemoAccountService.Properties("gone@example.com", null), accounts)
                .availableRoles()).isEmpty();
    }

    @Test
    void demoAccountsAreRecognisedWhateverTheCaseOfTheConfiguredEmail() {
        AuthenticatedUser merchant = account("shop@example.com", Role.MERCHANT);
        DemoAccountService service = new DemoAccountService(
                new DemoAccountService.Properties(null, " Shop@Example.com "), accounts);

        assertThat(service.isDemoAccount(merchant)).isTrue();
        assertThat(service.isDemoAccount(new AuthenticatedUser(UUID.randomUUID(), "other@example.com", "x", Role.MERCHANT)))
                .isFalse();
    }
}
