package com.merchantcommerce.platform.checkout;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Client idempotency keys (PRD AC12, AC23), scoped per customer. The first thing a command does is
 * claim its key with {@code INSERT … ON CONFLICT DO NOTHING}, in the command's own transaction:
 * <ul>
 *   <li>inserted → this request owns the key and continues;</li>
 *   <li>already there with the same request fingerprint → replay the stored result;</li>
 *   <li>already there with a different fingerprint → rejected (422).</li>
 * </ul>
 * If an identical request is still running, PostgreSQL makes the INSERT wait on the unique index until
 * that transaction ends: committed → we replay it; rolled back → the key is free and we proceed.
 */
@Component
class IdempotencyKeys {

    /** The two key tables. Table and column names are fixed here, never taken from input. */
    enum Scope {
        CHECKOUT("checkout_idempotency_key", "customer_order_id"),
        PAYMENT_ATTEMPT("checkout_payment_attempt_key", "payment_attempt_id");

        final String table;
        final String resultColumn;

        Scope(String table, String resultColumn) {
            this.table = table;
            this.resultColumn = resultColumn;
        }
    }

    private final JdbcClient jdbc;

    IdempotencyKeys(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @return the earlier result if this key was already used with the same request */
    Optional<UUID> claim(Scope scope, UUID customerUserId, String key, String requestHash, UUID resultId, Instant now) {
        int inserted = jdbc.sql("""
                INSERT INTO %s (customer_user_id, idempotency_key, request_hash, %s, created_at)
                VALUES (:user, :key, :hash, :result, :now)
                ON CONFLICT (customer_user_id, idempotency_key) DO NOTHING
                """.formatted(scope.table, scope.resultColumn))
            .param("user", customerUserId).param("key", key).param("hash", requestHash)
            .param("result", resultId).param("now", Timestamp.from(now))
            .update();
        if (inserted == 1) {
            return Optional.empty();
        }
        record Earlier(String hash, UUID resultId) {
        }
        Earlier earlier = jdbc.sql("""
                SELECT request_hash, %s AS result_id FROM %s WHERE customer_user_id = :user AND idempotency_key = :key
                """.formatted(scope.resultColumn, scope.table))
            .param("user", customerUserId).param("key", key)
            .query((rs, i) -> new Earlier(rs.getString("request_hash"), rs.getObject("result_id", UUID.class)))
            .single();
        if (!earlier.hash().equals(requestHash)) {
            throw new IdempotencyKeyReusedException();
        }
        return Optional.of(earlier.resultId());
    }

    static String sha256(String canonical) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available", e);
        }
    }

    /** Same key, different request: rejected, never silently treated as a new one. */
    static class IdempotencyKeyReusedException extends RuntimeException {
        IdempotencyKeyReusedException() {
            super("This Idempotency-Key was already used for a different request");
        }
    }
}
