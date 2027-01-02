package com.merchantcommerce.platform.helpdesk;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.merchantcommerce.platform.common.web.ConflictException;
import com.merchantcommerce.platform.common.web.NotFoundException;
import com.merchantcommerce.platform.helpdesk.HandoverService.Customer;
import com.merchantcommerce.platform.helpdesk.SampleOrders.Kind;
import com.merchantcommerce.platform.helpdesk.SampleOrders.SampleCustomer;
import com.merchantcommerce.platform.order.api.OrderSummary;
import com.merchantcommerce.platform.order.api.OrderSupport;
import com.merchantcommerce.platform.order.api.OrderSupport.OrderDetail;
import com.merchantcommerce.platform.order.api.OrderSupport.StorePart;
import com.merchantcommerce.platform.payment.api.PaymentSupport;
import com.merchantcommerce.platform.payment.api.PaymentSupport.Payment;
import com.merchantcommerce.platform.refund.api.RefundSupport;
import com.merchantcommerce.platform.refund.api.RefundSupport.Refund;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * For the support application only (see {@link HelpdeskSecurity}). Every path names the customer, and every
 * order is looked up as that customer's: another one's is 404.
 */
@RestController
@RequestMapping("/api/internal/support")
class HelpdeskController {

    record RedemptionRequest(@NotBlank @Size(max = 200) String pass) {
    }

    /** {@code approvalId} makes a repeat harmless; {@code approvedBy} is the member of staff, for the audit. */
    record ApprovedRequest(@NotNull UUID approvalId, @NotBlank @Size(max = 200) String approvedBy) {
    }

    /** No {@code kinds}: the set the demo uses. */
    record SampleRequest(List<@NotNull Kind> kinds) {
    }

    /** Everything about one order that a customer may be told. No email address, card or provider reference. */
    record OrderResponse(UUID id, String status, long totalPaise, Instant createdAt, Payment payment,
                         List<StorePart> parts, List<Refund> refunds) {
    }

    private final HandoverService handovers;
    private final HelpdeskActions actions;
    private final SampleOrders samples;
    private final OrderSupport orders;
    private final PaymentSupport payments;
    private final RefundSupport refunds;
    private final HelpdeskProperties properties;

    HelpdeskController(HandoverService handovers, HelpdeskActions actions, SampleOrders samples, OrderSupport orders,
                       PaymentSupport payments, RefundSupport refunds, HelpdeskProperties properties) {
        this.handovers = handovers;
        this.actions = actions;
        this.samples = samples;
        this.orders = orders;
        this.payments = payments;
        this.refunds = refunds;
        this.properties = properties;
    }

    @PostMapping("/handovers/redemptions")
    Customer redeem(@Valid @RequestBody RedemptionRequest request) {
        return handovers.redeem(request.pass());
    }

    /** The latest orders, or with {@code number} the ones that have it, however old. */
    @GetMapping("/customers/{customerId}/orders")
    List<OrderSummary> orders(@PathVariable UUID customerId,
                              @RequestParam(required = false) @Pattern(regexp = "[0-9a-f]{8}") String number) {
        return number == null ? orders.ordersOf(customerId) : orders.ordersWithNumber(customerId, number);
    }

    @GetMapping("/customers/{customerId}/orders/{orderId}")
    OrderResponse order(@PathVariable UUID customerId, @PathVariable UUID orderId) {
        OrderDetail order = orders.orderOf(orderId, customerId);
        OrderSummary summary = order.summary();
        return new OrderResponse(summary.id(), summary.status(), summary.totalPaise(), summary.createdAt(),
                payments.latestPaymentOf(orderId).orElse(null), order.parts(), refunds.refundsOf(orderId));
    }

    /** Cancels one store's accepted part. 409 if it has shipped meanwhile. Safe to repeat with the same approval. */
    @PostMapping("/customers/{customerId}/orders/{orderId}/parts/{partId}/cancellation")
    OrderResponse cancel(@PathVariable UUID customerId, @PathVariable UUID orderId, @PathVariable UUID partId,
                         @Valid @RequestBody ApprovedRequest request) {
        requirePart(customerId, orderId, partId);
        actions.cancel(request.approvalId(), request.approvedBy(), customerId, partId);
        return order(customerId, orderId);
    }

    /** Tries a failed refund once more and waits for the provider. Safe to repeat with the same approval. */
    @PostMapping("/customers/{customerId}/orders/{orderId}/refunds/{refundId}/retry")
    OrderResponse retryRefund(@PathVariable UUID customerId, @PathVariable UUID orderId, @PathVariable UUID refundId,
                              @Valid @RequestBody ApprovedRequest request) {
        actions.startRefundRetry(request.approvalId(), request.approvedBy(), customerId, orderId, refundId)
                .ifPresent(refunds::send);
        return order(customerId, orderId);
    }

    /** 202: the next check with the provider happens now instead of later. Its answer decides, nobody here. */
    @PostMapping("/customers/{customerId}/orders/{orderId}/payment-check")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void checkPayment(@PathVariable UUID customerId, @PathVariable UUID orderId) {
        orders.orderOf(orderId, customerId);
        Payment payment = payments.latestPaymentOf(orderId)
                .orElseThrow(() -> new ConflictException("There is no payment to check for this order"));
        payments.requestCheck(payment.attemptId(), HelpdeskActions.SUPPORT_SERVICE);
    }

    @PostMapping("/sample-customers")
    @ResponseStatus(HttpStatus.CREATED)
    SampleCustomer createSampleCustomer(@Valid @RequestBody SampleRequest request) {
        requireSamples();
        Set<Kind> kinds = request.kinds() == null || request.kinds().isEmpty()
                ? SampleOrders.demoKinds() : new LinkedHashSet<>(request.kinds());
        return samples.create(kinds);
    }

    /** Plays a sample store shipping its part (tests: an order that ships while a cancellation waits). */
    @PostMapping("/customers/{customerId}/orders/{orderId}/parts/{partId}/sample-shipment")
    OrderResponse shipSample(@PathVariable UUID customerId, @PathVariable UUID orderId, @PathVariable UUID partId) {
        requireSamples();
        samples.ship(customerId, orderId, partId);
        return order(customerId, orderId);
    }

    private void requirePart(UUID customerId, UUID orderId, UUID partId) {
        if (orders.orderOf(orderId, customerId).parts().stream().noneMatch(p -> p.id().equals(partId))) {
            throw new NotFoundException("Order not found");
        }
    }

    private void requireSamples() {
        if (!properties.samples()) {
            throw new NotFoundException("Sample customers are switched off");
        }
    }

    /** For the health of the connection: the support application asks this to see whether its token works. */
    @GetMapping("/ping")
    Map<String, Boolean> ping() {
        return Map.of("samples", properties.samples());
    }
}
