package com.merchantcommerce.platform.helpdesk;

import java.util.UUID;

import com.merchantcommerce.platform.common.web.NotFoundException;
import com.merchantcommerce.platform.identity.api.AuthenticatedUser;
import com.merchantcommerce.platform.identity.api.DemoAccounts;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The "Get help" button. CUSTOMER role only (SecurityConfig). */
@RestController
@RequestMapping("/api/support")
class HandoverController {

    private final HandoverService handovers;
    private final HelpdeskProperties properties;
    private final DemoAccounts demoAccounts;

    HandoverController(HandoverService handovers, HelpdeskProperties properties, DemoAccounts demoAccounts) {
        this.handovers = handovers;
        this.properties = properties;
        this.demoAccounts = demoAccounts;
    }

    record AvailabilityResponse(boolean available) {
    }

    record HandoverRequest(UUID orderId) {
    }

    record HandoverResponse(String url) {
    }

    @GetMapping
    AvailabilityResponse availability() {
        return new AvailabilityResponse(properties.siteEnabled());
    }

    /**
     * Where to send the browser. The pass is behind the {@code #}: browsers don't send that part to
     * servers, so it ends up in no log and no Referer header.
     *
     * <p>All visitors share the demo customer and would read each other's conversations. For that account
     * the link leads to the support site without a pass, where each visitor starts a demo of their own.
     */
    @PostMapping("/handovers")
    @ResponseStatus(HttpStatus.CREATED)
    HandoverResponse create(@RequestBody HandoverRequest request, @AuthenticationPrincipal AuthenticatedUser user) {
        if (!properties.siteEnabled()) {
            throw new NotFoundException("Support is not available");
        }
        if (demoAccounts.isDemoAccount(user)) {
            return new HandoverResponse(properties.siteUrl() + "/");
        }
        return new HandoverResponse(properties.siteUrl() + "/#pass=" + handovers.createPass(user, request.orderId()));
    }
}
