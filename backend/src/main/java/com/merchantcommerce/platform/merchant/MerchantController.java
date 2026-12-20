package com.merchantcommerce.platform.merchant;

import java.time.Instant;

import com.merchantcommerce.platform.identity.api.AuthenticatedUser;
import com.merchantcommerce.platform.merchant.api.MerchantStatus;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class MerchantController {

    private final MerchantService merchantService;

    MerchantController(MerchantService merchantService) {
        this.merchantService = merchantService;
    }

    record ApplicationRequest(
            @NotBlank @Email @Size(max = 320) String email,
            @NotBlank @Size(min = 8, max = 72) String password,
            @NotBlank @Size(max = 100) String displayName,
            @NotBlank @Size(max = 100) String storeName) {
    }

    record MerchantResponse(String id, String name, MerchantStatus status, Instant createdAt) {
        static MerchantResponse of(Merchant merchant) {
            return new MerchantResponse(merchant.getId().toString(), merchant.getName(), merchant.getStatus(), merchant.getCreatedAt());
        }
    }

    /** Public: anyone can apply to sell. The store starts PENDING until an administrator activates it. */
    @PostMapping("/api/merchant-applications")
    @ResponseStatus(HttpStatus.CREATED)
    MerchantResponse apply(@Valid @RequestBody ApplicationRequest request) {
        return MerchantResponse.of(merchantService.apply(
                request.email(), request.password(), request.displayName(), request.storeName()));
    }

    @GetMapping("/api/merchant/store")
    MerchantResponse ownStore(@AuthenticationPrincipal AuthenticatedUser user) {
        return MerchantResponse.of(merchantService.ownStore(user.id()));
    }
}
