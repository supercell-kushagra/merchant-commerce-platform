package com.merchantcommerce.platform.order;

import java.util.List;
import java.util.UUID;

import com.merchantcommerce.platform.common.web.NotFoundException;
import com.merchantcommerce.platform.identity.api.AuthenticatedUser;
import com.merchantcommerce.platform.merchant.api.MerchantDirectory;
import com.merchantcommerce.platform.order.MerchantOrderService.Action;
import com.merchantcommerce.platform.order.MerchantOrderService.MerchantOrderView;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** A merchant's paid orders. MERCHANT role only ({@code /api/merchant/**} in SecurityConfig). */
@RestController
@RequestMapping("/api/merchant/orders")
class MerchantOrderController {

    private final MerchantOrderService orders;
    private final MerchantDirectory merchants;

    MerchantOrderController(MerchantOrderService orders, MerchantDirectory merchants) {
        this.orders = orders;
        this.merchants = merchants;
    }

    @GetMapping
    List<MerchantOrderView> list(@AuthenticationPrincipal AuthenticatedUser user) {
        return orders.listForMerchant(storeOf(user));
    }

    @GetMapping("/{id}")
    MerchantOrderView get(@PathVariable UUID id, @AuthenticationPrincipal AuthenticatedUser user) {
        return orders.viewForMerchant(id, storeOf(user));
    }

    @PostMapping("/{id}/accept")
    MerchantOrderView accept(@PathVariable UUID id, @AuthenticationPrincipal AuthenticatedUser user) {
        return orders.merchantAction(id, storeOf(user), user.id(), Action.ACCEPT);
    }

    @PostMapping("/{id}/reject")
    MerchantOrderView reject(@PathVariable UUID id, @AuthenticationPrincipal AuthenticatedUser user) {
        return orders.merchantAction(id, storeOf(user), user.id(), Action.REJECT);
    }

    @PostMapping("/{id}/ship")
    MerchantOrderView ship(@PathVariable UUID id, @AuthenticationPrincipal AuthenticatedUser user) {
        return orders.merchantAction(id, storeOf(user), user.id(), Action.SHIP);
    }

    @PostMapping("/{id}/deliver")
    MerchantOrderView deliver(@PathVariable UUID id, @AuthenticationPrincipal AuthenticatedUser user) {
        return orders.merchantAction(id, storeOf(user), user.id(), Action.DELIVER);
    }

    private UUID storeOf(AuthenticatedUser user) {
        return merchants.merchantIdOwnedBy(user.id()).orElseThrow(() -> new NotFoundException("No store for this account"));
    }
}
