package com.merchantcommerce.platform.payment;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.UUID;

import com.merchantcommerce.platform.common.web.NotFoundException;
import com.merchantcommerce.platform.payment.api.PaymentAttempts;
import com.merchantcommerce.platform.payment.api.PaymentGateway;
import com.merchantcommerce.platform.payment.api.PaymentGateway.ProviderTimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class PaymentAttemptService implements PaymentAttempts {

    private static final Logger log = LoggerFactory.getLogger(PaymentAttemptService.class);

    private final JdbcClient jdbc;
    private final PaymentGateway gateway;
    private final PaymentOutcomeService outcomes;
    private final Clock clock;

    PaymentAttemptService(JdbcClient jdbc, PaymentGateway gateway, PaymentOutcomeService outcomes, Clock clock) {
        this.jdbc = jdbc;
        this.gateway = gateway;
        this.outcomes = outcomes;
        this.clock = clock;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void open(UUID attemptId, UUID customerOrderId, UUID customerUserId, long amountPaise, String cardLast4) {
        Timestamp now = Timestamp.from(clock.instant());
        jdbc.sql("""
                INSERT INTO payment_attempt (id, customer_order_id, customer_user_id, amount_paise, card_last4, status, created_at, updated_at)
                VALUES (:id, :order, :customer, :amount, :last4, 'IN_PROGRESS', :now, :now)
                """)
            .param("id", attemptId).param("order", customerOrderId).param("customer", customerUserId)
            .param("amount", amountPaise).param("last4", cardLast4).param("now", now)
            .update();
    }

    /**
     * Step 2 of "commit intent → call provider → commit outcome". Not transactional on purpose: no
     * database connection or lock is held while waiting for the provider.
     */
    @Override
    public String submit(UUID attemptId, String cardNumber) {
        long amount = jdbc.sql("SELECT amount_paise FROM payment_attempt WHERE id = :id")
                .param("id", attemptId).query(Long.class).single();
        try {
            gateway.charge(attemptId, amount, cardNumber);
        } catch (ProviderTimeoutException e) {
            log.warn("Provider did not answer for attempt {}: marking UNKNOWN", attemptId);
            outcomes.markUnknown(attemptId);
        } catch (RuntimeException e) {
            // We can't tell whether the request reached the provider, so this is not a failure either.
            log.error("Provider call failed for attempt {}: marking UNKNOWN", attemptId, e);
            outcomes.markUnknown(attemptId);
        }
        return statusOf(attemptId);
    }

    @Override
    @Transactional(readOnly = true)
    public AttemptView view(UUID attemptId, UUID customerUserId) {
        return jdbc.sql("""
                SELECT id, customer_order_id, status, amount_paise FROM payment_attempt
                WHERE id = :id AND customer_user_id = :customer
                """)
            .param("id", attemptId).param("customer", customerUserId)
            .query((rs, i) -> new AttemptView(rs.getObject("id", UUID.class), rs.getObject("customer_order_id", UUID.class),
                    rs.getString("status"), rs.getLong("amount_paise")))
            .optional()
            .orElseThrow(() -> new NotFoundException("Payment attempt not found"));
    }

    private String statusOf(UUID attemptId) {
        return jdbc.sql("SELECT status FROM payment_attempt WHERE id = :id")
                .param("id", attemptId).query(String.class).single();
    }
}
