package com.merchantcommerce.platform.merchant;

import java.util.List;
import java.util.UUID;

import com.merchantcommerce.platform.identity.api.AuthenticatedUser;
import com.merchantcommerce.platform.merchant.MerchantController.MerchantResponse;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Administrator actions on merchants. {@code /api/admin/**} requires the ADMIN role (SecurityConfig). */
@RestController
@RequestMapping("/api/admin/merchants")
class AdminMerchantController {

    private final MerchantService merchantService;

    AdminMerchantController(MerchantService merchantService) {
        this.merchantService = merchantService;
    }

    @GetMapping
    List<MerchantResponse> list() {
        return merchantService.listAll().stream().map(MerchantResponse::of).toList();
    }

    @PostMapping("/{merchantId}/activate")
    MerchantResponse activate(@PathVariable UUID merchantId, @AuthenticationPrincipal AuthenticatedUser admin) {
        return MerchantResponse.of(merchantService.activate(merchantId, admin.id()));
    }

    @PostMapping("/{merchantId}/suspend")
    MerchantResponse suspend(@PathVariable UUID merchantId, @AuthenticationPrincipal AuthenticatedUser admin) {
        return MerchantResponse.of(merchantService.suspend(merchantId, admin.id()));
    }
}
