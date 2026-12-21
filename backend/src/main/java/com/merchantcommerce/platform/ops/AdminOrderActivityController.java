package com.merchantcommerce.platform.ops;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * ADMIN role only ({@code /api/admin/**} in SecurityConfig). What happened to one customer order, in
 * order. It reflects events already consumed, so it can lag the order itself by a second or two.
 */
@RestController
class AdminOrderActivityController {

    record Activity(UUID eventId, String eventType, Instant occurredAt, JsonNode details) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;

    AdminOrderActivityController(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @GetMapping("/api/admin/orders/{customerOrderId}/activity")
    @Transactional(readOnly = true)
    List<Activity> activity(@PathVariable UUID customerOrderId) {
        return jdbc.sql("""
                SELECT event_id, event_type, occurred_at, details::text AS details FROM ops_order_activity
                WHERE customer_order_id = :id ORDER BY occurred_at, recorded_at
                """)
            .param("id", customerOrderId)
            .query((rs, i) -> new Activity(rs.getObject("event_id", UUID.class), rs.getString("event_type"),
                    rs.getTimestamp("occurred_at").toInstant(), json.readTree(rs.getString("details"))))
            .list();
    }
}
