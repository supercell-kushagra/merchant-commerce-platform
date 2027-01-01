package com.merchantcommerce.platform.helpdesk;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

import com.merchantcommerce.platform.common.web.NotFoundException;
import com.merchantcommerce.platform.identity.api.AuthenticatedUser;
import com.merchantcommerce.platform.order.api.OrderSupport;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Signs a customer in to the support site without a second password: the marketplace gives the browser a
 * random pass, and the support application exchanges it for the customer's ID. A pass works once and for
 * two minutes. Only its hash is stored.
 */
@Service
class HandoverService {

    static final Duration VALID_FOR = Duration.ofMinutes(2);

    record Customer(UUID customerId, String displayName, UUID orderId) {
    }

    private final JdbcClient jdbc;
    private final OrderSupport orders;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    HandoverService(JdbcClient jdbc, OrderSupport orders, Clock clock) {
        this.jdbc = jdbc;
        this.orders = orders;
        this.clock = clock;
    }

    /** @param orderId the order the customer was looking at, or null. It must be their own (else 404). */
    @Transactional
    String createPass(AuthenticatedUser customer, UUID orderId) {
        if (orderId != null) {
            orders.orderOf(orderId, customer.id());
        }
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String pass = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        Instant now = clock.instant();
        jdbc.sql("DELETE FROM helpdesk_handover WHERE expires_at < :cutoff")
            .param("cutoff", Timestamp.from(now.minus(Duration.ofDays(1)))).update();
        jdbc.sql("""
                INSERT INTO helpdesk_handover (token_hash, customer_user_id, display_name, customer_order_id, created_at, expires_at)
                VALUES (:hash, :customer, :name, :order, :now, :expires)
                """)
            .param("hash", hash(pass)).param("customer", customer.id()).param("name", customer.displayName())
            .param("order", orderId, Types.OTHER)
            .param("now", Timestamp.from(now)).param("expires", Timestamp.from(now.plus(VALID_FOR)))
            .update();
        return pass;
    }

    /**
     * One UPDATE both checks and uses up the pass, so of two simultaneous attempts only one succeeds.
     * Unknown, used and expired passes all get the same answer.
     */
    @Transactional
    Customer redeem(String pass) {
        Timestamp now = Timestamp.from(clock.instant());
        return jdbc.sql("""
                UPDATE helpdesk_handover SET used_at = :now
                WHERE token_hash = :hash AND used_at IS NULL AND expires_at > :now
                RETURNING customer_user_id, display_name, customer_order_id
                """)
            .param("now", now).param("hash", hash(pass))
            .query((rs, i) -> new Customer(rs.getObject("customer_user_id", UUID.class), rs.getString("display_name"),
                    rs.getObject("customer_order_id", UUID.class)))
            .optional()
            .orElseThrow(() -> new NotFoundException("This link has expired or was already used"));
    }

    private static String hash(String pass) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(pass.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every Java platform has SHA-256
        }
    }
}
