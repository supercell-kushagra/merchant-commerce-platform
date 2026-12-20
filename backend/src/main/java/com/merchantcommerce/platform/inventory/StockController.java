package com.merchantcommerce.platform.inventory;

import java.util.UUID;

import com.merchantcommerce.platform.common.web.NotFoundException;
import com.merchantcommerce.platform.identity.api.AuthenticatedUser;
import com.merchantcommerce.platform.inventory.api.StockLevel;
import com.merchantcommerce.platform.merchant.api.MerchantDirectory;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class StockController {

    private final StockService stockService;
    private final MerchantDirectory merchants;

    StockController(StockService stockService, MerchantDirectory merchants) {
        this.stockService = stockService;
        this.merchants = merchants;
    }

    /** A delta, not an absolute value: "set stock to 10" would silently overwrite a concurrent change. */
    record AdjustmentRequest(
            @NotNull @Min(-100_000) @Max(100_000) Integer delta,
            @NotBlank @Size(max = 200) String reason) {
    }

    record StockResponse(int onHand, int reserved, int available) {
        static StockResponse of(StockLevel level) {
            return new StockResponse(level.onHand(), level.reserved(), level.available());
        }
    }

    @PostMapping("/api/merchant/products/{productId}/stock-adjustments")
    StockResponse adjust(@PathVariable UUID productId,
                         @Valid @RequestBody AdjustmentRequest request,
                         @AuthenticationPrincipal AuthenticatedUser user) {
        if (request.delta() == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "delta must not be zero");
        }
        UUID merchantId = merchants.merchantIdOwnedBy(user.id())
                .orElseThrow(() -> new NotFoundException("No store for this account"));
        return StockResponse.of(stockService.adjust(productId, merchantId, user.id(), request.delta(), request.reason().trim()));
    }
}
