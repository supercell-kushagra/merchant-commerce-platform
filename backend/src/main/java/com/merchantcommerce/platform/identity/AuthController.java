package com.merchantcommerce.platform.identity;

import com.merchantcommerce.platform.common.web.NotFoundException;
import com.merchantcommerce.platform.identity.api.AuthenticatedUser;
import com.merchantcommerce.platform.identity.api.Role;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * JSON login for the single-page app. Logout is handled by Spring Security at
 * {@code POST /api/auth/logout}.
 */
@RestController
@RequestMapping("/api/auth")
class AuthController {

    private final UserAccountService accounts;
    private final DemoAccountService demoAccounts;
    private final AuthenticationManager authenticationManager;
    private final SecurityContextRepository securityContextRepository;
    private final SecurityContextHolderStrategy contextHolder = SecurityContextHolder.getContextHolderStrategy();

    AuthController(UserAccountService accounts,
                   DemoAccountService demoAccounts,
                   AuthenticationManager authenticationManager,
                   SecurityContextRepository securityContextRepository) {
        this.accounts = accounts;
        this.demoAccounts = demoAccounts;
        this.authenticationManager = authenticationManager;
        this.securityContextRepository = securityContextRepository;
    }

    record RegisterRequest(
            @NotBlank @Email @Size(max = 320) String email,
            // BCrypt only uses the first 72 bytes of a password, so longer passwords are rejected.
            @NotBlank @Size(min = 8, max = 72) String password,
            @NotBlank @Size(max = 100) String displayName) {
    }

    record LoginRequest(@NotBlank String email, @NotBlank String password) {
    }

    record DemoLoginRequest(@NotNull Role role) {
    }

    record DemoAccountsResponse(List<Role> roles) {
    }

    /** {@code demo}: a shared demo account, so the UI can say so and hide what it may not do. */
    record UserResponse(String id, String email, String displayName, Role role, boolean demo) {
    }

    private UserResponse response(AuthenticatedUser user) {
        return new UserResponse(user.id().toString(), user.email(), user.displayName(), user.role(),
                demoAccounts.isDemoAccount(user));
    }

    /** Self-registration always creates a CUSTOMER. Merchant and admin accounts are created elsewhere. */
    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    UserResponse register(@Valid @RequestBody RegisterRequest request) {
        return response(accounts.register(request.email(), request.password(), request.displayName(), Role.CUSTOMER));
    }

    @PostMapping("/login")
    UserResponse login(@Valid @RequestBody LoginRequest request,
                       HttpServletRequest httpRequest,
                       HttpServletResponse httpResponse) {
        // Throws AuthenticationException on bad credentials; mapped to 401 by IdentityExceptionHandler.
        authenticationManager.authenticate(
                UsernamePasswordAuthenticationToken.unauthenticated(request.email(), request.password()));

        return response(signIn(accounts.findAuthenticatedUser(request.email()), httpRequest, httpResponse));
    }

    /** Which one-click demo accounts the login page may offer (none unless the operator configured them). */
    @GetMapping("/demo-accounts")
    DemoAccountsResponse demoAccounts() {
        return new DemoAccountsResponse(demoAccounts.availableRoles());
    }

    /**
     * Signs in as the shared demo account for this role, without a password. 404 for a role with no
     * demo account, which always includes ADMIN.
     */
    @PostMapping("/demo-login")
    UserResponse demoLogin(@Valid @RequestBody DemoLoginRequest request,
                           HttpServletRequest httpRequest,
                           HttpServletResponse httpResponse) {
        AuthenticatedUser user = demoAccounts.demoUser(request.role())
                .orElseThrow(() -> new NotFoundException("No demo account for this role"));
        return response(signIn(user, httpRequest, httpResponse));
    }

    private AuthenticatedUser signIn(AuthenticatedUser user, HttpServletRequest httpRequest, HttpServletResponse httpResponse) {
        // Session fixation protection: never keep a session ID that existed before login.
        if (httpRequest.getSession(false) != null) {
            httpRequest.changeSessionId();
        }

        var authentication = UsernamePasswordAuthenticationToken.authenticated(
                user, null, List.of(new SimpleGrantedAuthority("ROLE_" + user.role().name())));
        SecurityContext context = contextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        contextHolder.setContext(context);
        securityContextRepository.saveContext(context, httpRequest, httpResponse);
        return user;
    }

    @GetMapping("/me")
    UserResponse me(@AuthenticationPrincipal AuthenticatedUser user) {
        return response(user);
    }

    /**
     * The SPA calls this once on start-up. Resolving the deferred token makes Spring Security set the
     * {@code XSRF-TOKEN} cookie, which the SPA echoes back in the {@code X-XSRF-TOKEN} header.
     */
    @GetMapping("/csrf")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void csrf(CsrfToken token) {
        token.getToken();
    }
}
