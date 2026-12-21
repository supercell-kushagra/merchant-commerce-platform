package com.merchantcommerce.platform.order;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.merchantcommerce.platform.identity.api.AuthenticatedUser;
import com.merchantcommerce.platform.order.OrderService.LineView;
import com.merchantcommerce.platform.order.OrderService.MerchantOrderView;
import com.merchantcommerce.platform.order.OrderService.OrderView;
import com.merchantcommerce.platform.order.api.OrderSummary;
import com.merchantcommerce.platform.refund.api.RefundObligations.RefundSummary;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** A customer's own orders. CUSTOMER role only (SecurityConfig). */
@RestController
@RequestMapping("/api/orders")
class OrderController {

    private final OrderService orders;

    OrderController(OrderService orders) {
        this.orders = orders;
    }

    record SummaryResponse(String id, String status, String paymentStatus, long totalPaise, Instant createdAt,
                           Instant expiresAt) {
        static SummaryResponse of(OrderSummary s) {
            return new SummaryResponse(s.id().toString(), s.status(), s.paymentStatus(), s.totalPaise(), s.createdAt(),
                    s.expiresAt());
        }
    }

    record LineResponse(String productId, String productName, long unitPricePaise, int quantity, long lineTotalPaise) {
        static LineResponse of(LineView l) {
            return new LineResponse(l.productId().toString(), l.productName(), l.unitPricePaise(), l.quantity(), l.lineTotalPaise());
        }
    }

    record MerchantOrderResponse(String id, String merchantId, String merchantName, String status, long subtotalPaise,
                                 Instant decisionDeadline, List<LineResponse> lines) {
        static MerchantOrderResponse of(MerchantOrderView m) {
            return new MerchantOrderResponse(m.id().toString(), m.merchantId().toString(), m.merchantName(), m.status(),
                    m.subtotalPaise(), m.decisionDeadline(), m.lines().stream().map(LineResponse::of).toList());
        }
    }

    record OrderResponse(String id, String status, String paymentStatus, long totalPaise, Instant createdAt,
                         Instant expiresAt, List<MerchantOrderResponse> merchantOrders, List<RefundSummary> refunds) {
        static OrderResponse of(OrderView v) {
            return new OrderResponse(v.summary().id().toString(), v.summary().status(), v.summary().paymentStatus(),
                    v.summary().totalPaise(),
                    v.summary().createdAt(), v.summary().expiresAt(),
                    v.merchantOrders().stream().map(MerchantOrderResponse::of).toList(), v.refunds());
        }
    }

    @GetMapping
    List<SummaryResponse> list(@AuthenticationPrincipal AuthenticatedUser user) {
        return orders.listForCustomer(user.id()).stream().map(SummaryResponse::of).toList();
    }

    @GetMapping("/{orderId}")
    OrderResponse get(@PathVariable UUID orderId, @AuthenticationPrincipal AuthenticatedUser user) {
        return OrderResponse.of(orders.viewForCustomer(orderId, user.id()));
    }
}
