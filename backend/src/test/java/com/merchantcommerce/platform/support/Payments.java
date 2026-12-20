package com.merchantcommerce.platform.support;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.merchantcommerce.platform.payment.api.WebhookSecret;
import com.merchantcommerce.platform.payment.api.WebhookSignature;

import jakarta.servlet.http.Cookie;

import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Payment steps for tests: pay with a simulator test card, deliver the simulator's queued webhooks
 * through the real webhook endpoint (MockMvc instead of HTTP), or send a hand-made signed webhook.
 */
public final class Payments {

    public static final String SUCCESS = "4242424242424242";
    public static final String DECLINE = "4000000000000002";
    public static final String TIMEOUT = "4000000000000119";
    public static final String DUPLICATE_EVENTS = "4000000000000259";
    public static final String NO_RESPONSE = "4000000000009995";

    private final MockMvc mvc;
    private final JdbcClient jdbc;
    private final WebhookSecret secret;

    public Payments(MockMvc mvc, JdbcClient jdbc, WebhookSecret secret) {
        this.mvc = mvc;
        this.jdbc = jdbc;
        this.secret = secret;
    }

    public ResultActions pay(Cookie customer, String orderId, String idempotencyKey, String cardNumber) throws Exception {
        return mvc.perform(post("/api/orders/{id}/payment-attempts", orderId).with(csrf()).cookie(customer)
                .header("Idempotency-Key", idempotencyKey)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"cardNumber\": \"" + cardNumber + "\"}"));
    }

    /** Delivers every webhook the simulator has queued for this attempt, in order. @return how many */
    public int deliverWebhooks(String attemptId) throws Exception {
        record Delivery(UUID id, String body) {
        }
        List<Delivery> due = jdbc.sql("""
                SELECT id, body FROM paymentsim_delivery
                WHERE attempt_id = :attempt AND delivered_at IS NULL ORDER BY due_at
                """)
            .param("attempt", UUID.fromString(attemptId))
            .query((rs, i) -> new Delivery(rs.getObject("id", UUID.class), rs.getString("body")))
            .list();
        for (Delivery delivery : due) {
            webhook(delivery.body(), signature(delivery.body(), Instant.now()));
            jdbc.sql("UPDATE paymentsim_delivery SET delivered_at = now() WHERE id = :id").param("id", delivery.id()).update();
        }
        return due.size();
    }

    public ResultActions webhook(String body, String signatureHeader) throws Exception {
        var request = post("/api/webhooks/payment-simulator").contentType(MediaType.APPLICATION_JSON).content(body);
        if (signatureHeader != null) {
            request.header(WebhookSignature.HEADER, signatureHeader);
        }
        return mvc.perform(request);
    }

    public String signature(String body, Instant signedAt) {
        return WebhookSignature.header(secret.value(), signedAt.getEpochSecond(), body);
    }

    /** A correctly signed provider event, sent now. */
    public ResultActions event(String eventId, String attemptId, String type) throws Exception {
        String body = eventBody(eventId, attemptId, type);
        return webhook(body, signature(body, Instant.now()));
    }

    public static String eventBody(String eventId, String attemptId, String type) {
        return "{\"eventId\":\"%s\",\"attemptId\":\"%s\",\"type\":\"%s\"}".formatted(eventId, attemptId, type);
    }

    public String attemptStatus(String attemptId) {
        return jdbc.sql("SELECT status FROM payment_attempt WHERE id = :id")
                .param("id", UUID.fromString(attemptId)).query(String.class).single();
    }

    public long count(String sql, String id) {
        return jdbc.sql(sql).param("id", UUID.fromString(id)).query(Long.class).single();
    }
}
