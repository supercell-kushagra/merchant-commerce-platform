package com.merchantcommerce.platform.order;

import java.util.List;
import java.util.UUID;

import com.merchantcommerce.platform.identity.api.AuthenticatedUser;
import com.merchantcommerce.platform.order.MerchantOrderService.MerchantOrderView;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** ADMIN role only ({@code /api/admin/**} in SecurityConfig). */
@RestController
@RequestMapping("/api/admin/merchant-orders")
class AdminMerchantOrderController {

    private static final List<String> STATUSES =
            List.of("PENDING_DECISION", "ACCEPTED", "REJECTED", "SHIPPED", "DELIVERED", "CANCELLED");

    private final MerchantOrderService orders;

    AdminMerchantOrderController(MerchantOrderService orders) {
        this.orders = orders;
    }

    @GetMapping
    List<MerchantOrderView> list(@RequestParam(defaultValue = "ACCEPTED") String status) {
        if (!STATUSES.contains(status)) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "Unknown status");
        }
        return orders.listByStatus(status);
    }

    @PostMapping("/{id}/cancel")
    MerchantOrderView cancel(@PathVariable UUID id, @AuthenticationPrincipal AuthenticatedUser admin) {
        return orders.adminCancel(id, admin.id());
    }
}
