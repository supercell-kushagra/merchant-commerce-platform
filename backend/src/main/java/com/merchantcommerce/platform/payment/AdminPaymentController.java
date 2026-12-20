package com.merchantcommerce.platform.payment;

import java.util.List;
import java.util.UUID;

import com.merchantcommerce.platform.identity.api.AuthenticatedUser;
import com.merchantcommerce.platform.payment.AdminPaymentService.AttentionItem;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** ADMIN role only ({@code /api/admin/**} in SecurityConfig). */
@RestController
@RequestMapping("/api/admin/payments")
class AdminPaymentController {

    private final AdminPaymentService payments;

    AdminPaymentController(AdminPaymentService payments) {
        this.payments = payments;
    }

    @GetMapping("/attention")
    List<AttentionItem> attention() {
        return payments.needingAttention();
    }

    /** 202: accepted; the result comes from the provider on the next reconciliation run. */
    @PostMapping("/{attemptId}/reconciliation-requests")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void requestReconciliation(@PathVariable UUID attemptId, @AuthenticationPrincipal AuthenticatedUser admin) {
        payments.requestReconciliation(attemptId, admin.id());
    }

    @PostMapping("/{attemptId}/escalation")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void escalate(@PathVariable UUID attemptId, @AuthenticationPrincipal AuthenticatedUser admin) {
        payments.escalate(attemptId, admin.id());
    }
}
