package com.merchantcommerce.platform.refund;

import java.util.List;
import java.util.UUID;

import com.merchantcommerce.platform.identity.api.AuthenticatedUser;
import com.merchantcommerce.platform.refund.AdminRefundService.ObligationView;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** ADMIN role only ({@code /api/admin/**} in SecurityConfig). */
@RestController
@RequestMapping("/api/admin/refunds")
class AdminRefundController {

    private final AdminRefundService views;
    private final RefundAttemptService attempts;
    private final RefundExecutor executor;

    AdminRefundController(AdminRefundService views, RefundAttemptService attempts, RefundExecutor executor) {
        this.views = views;
        this.attempts = attempts;
        this.executor = executor;
    }

    /** {@code status=ATTENTION} (default): failed, escalated or UNKNOWN. Or OUTSTANDING / REFUNDED. */
    @GetMapping
    List<ObligationView> list(@RequestParam(defaultValue = "ATTENTION") String status) {
        return switch (status) {
            case "ATTENTION" -> views.needingAttention();
            case "OUTSTANDING", "REFUNDED" -> views.byStatus(status);
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown status");
        };
    }

    @GetMapping("/{obligationId}")
    ObligationView get(@PathVariable UUID obligationId) {
        return views.get(obligationId);
    }

    /**
     * Starts a new attempt now and waits for the provider's answer. 409 while another attempt is
     * unresolved or once refunded; 422 if it would exceed the payment's refund limit.
     */
    @PostMapping("/{obligationId}/retries")
    ObligationView retry(@PathVariable UUID obligationId, @AuthenticationPrincipal AuthenticatedUser admin) {
        executor.send(attempts.startByAdmin(obligationId, admin.id()));
        return views.get(obligationId);
    }

    @PostMapping("/{obligationId}/reconciliation-requests")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void requestReconciliation(@PathVariable UUID obligationId, @AuthenticationPrincipal AuthenticatedUser admin) {
        attempts.requestReconciliation(obligationId, admin.id());
    }

    @ExceptionHandler(RefundLimitExceededException.class)
    ProblemDetail overLimit(RefundLimitExceededException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
        problem.setProperty("code", "REFUND_LIMIT_EXCEEDED");
        return problem;
    }
}
