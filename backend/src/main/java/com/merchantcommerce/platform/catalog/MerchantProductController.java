package com.merchantcommerce.platform.catalog;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.merchantcommerce.platform.catalog.ProductService.ProductDraft;
import com.merchantcommerce.platform.catalog.ProductService.ProductWithStock;
import com.merchantcommerce.platform.identity.api.AuthenticatedUser;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** A merchant's own products. {@code /api/merchant/**} requires the MERCHANT role (SecurityConfig). */
@RestController
@RequestMapping("/api/merchant/products")
class MerchantProductController {

    /** ₹10,00,000.00 in paise: a sanity limit for the demo marketplace. */
    static final long MAX_PRICE_PAISE = 100_000_000L;

    private final ProductService productService;

    MerchantProductController(ProductService productService) {
        this.productService = productService;
    }

    record ProductRequest(
            @NotBlank @Size(max = 120) String name,
            @NotNull @Size(max = 2000) String description,
            @NotNull @Min(1) @Max(MAX_PRICE_PAISE) Long pricePaise,
            @NotNull Boolean listed,
            @Size(max = 40) String imageKey) {

        ProductDraft draft() {
            return new ProductDraft(name, description, pricePaise, listed, imageKey);
        }
    }

    record OwnProductResponse(String id, String name, String description, long pricePaise, boolean listed,
                              String imageKey, int onHand, int reserved, int available, Instant createdAt) {
        static OwnProductResponse of(ProductWithStock p) {
            return new OwnProductResponse(p.product().getId().toString(), p.product().getName(),
                    p.product().getDescription(), p.product().getPricePaise(), p.product().isListed(),
                    p.product().getImageKey(),
                    p.stock().onHand(), p.stock().reserved(), p.stock().available(), p.product().getCreatedAt());
        }
    }

    @GetMapping
    List<OwnProductResponse> list(@AuthenticationPrincipal AuthenticatedUser user) {
        return productService.listOwn(productService.merchantIdOf(user.id())).stream().map(OwnProductResponse::of).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    OwnProductResponse create(@Valid @RequestBody ProductRequest request, @AuthenticationPrincipal AuthenticatedUser user) {
        return OwnProductResponse.of(productService.create(user, request.draft()));
    }

    @PutMapping("/{productId}")
    OwnProductResponse update(@PathVariable UUID productId,
                              @Valid @RequestBody ProductRequest request,
                              @AuthenticationPrincipal AuthenticatedUser user) {
        return OwnProductResponse.of(productService.update(user, productId, request.draft()));
    }
}
