package com.merchantcommerce.platform.cart;

import java.util.List;
import java.util.UUID;

import com.merchantcommerce.platform.cart.CartService.CartLine;
import com.merchantcommerce.platform.cart.CartService.CartView;
import com.merchantcommerce.platform.cart.CartService.MerchantGroup;
import com.merchantcommerce.platform.identity.api.AuthenticatedUser;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The caller's own cart only: every query is scoped by the logged-in user's ID. CUSTOMER role only. */
@RestController
@RequestMapping("/api/cart")
class CartController {

    private final CartService cartService;

    CartController(CartService cartService) {
        this.cartService = cartService;
    }

    record QuantityRequest(@NotNull @Min(1) @Max(CartService.MAX_QUANTITY) Integer quantity) {
    }

    record LineResponse(String productId, String name, long unitPricePaise, int quantity, long lineTotalPaise,
                        int available, boolean purchasable, String imageKey) {
        static LineResponse of(CartLine line) {
            return new LineResponse(line.product().id().toString(), line.product().name(), line.product().pricePaise(),
                    line.quantity(), line.lineTotalPaise(), line.available(), line.product().purchasable(),
                    line.product().imageKey());
        }
    }

    record GroupResponse(String merchantId, String merchantName, List<LineResponse> lines, long subtotalPaise) {
        static GroupResponse of(MerchantGroup group) {
            return new GroupResponse(group.merchantId().toString(), group.merchantName(),
                    group.lines().stream().map(LineResponse::of).toList(), group.subtotalPaise());
        }
    }

    record CartResponse(List<GroupResponse> groups, long totalPaise) {
        static CartResponse of(CartView view) {
            return new CartResponse(view.groups().stream().map(GroupResponse::of).toList(), view.totalPaise());
        }
    }

    @GetMapping
    CartResponse view(@AuthenticationPrincipal AuthenticatedUser user) {
        return CartResponse.of(cartService.view(user.id()));
    }

    @PutMapping("/items/{productId}")
    CartResponse setQuantity(@PathVariable UUID productId, @Valid @RequestBody QuantityRequest request,
                             @AuthenticationPrincipal AuthenticatedUser user) {
        cartService.setQuantity(user.id(), productId, request.quantity());
        return CartResponse.of(cartService.view(user.id()));
    }

    @DeleteMapping("/items/{productId}")
    @ResponseStatus(HttpStatus.OK)
    CartResponse remove(@PathVariable UUID productId, @AuthenticationPrincipal AuthenticatedUser user) {
        cartService.remove(user.id(), productId);
        return CartResponse.of(cartService.view(user.id()));
    }
}
