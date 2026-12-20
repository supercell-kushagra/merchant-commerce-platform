package com.merchantcommerce.platform.support;

import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;

/** Reads stock counters straight from the database, to check what a test did to them. */
public final class StockQueries {

    private final JdbcClient jdbc;

    public StockQueries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Counters(int onHand, int reserved) {
        public int available() {
            return onHand - reserved;
        }
    }

    public Counters of(String productId) {
        return jdbc.sql("SELECT on_hand, reserved FROM inventory_stock WHERE product_id = :id")
                .param("id", UUID.fromString(productId))
                .query((rs, i) -> new Counters(rs.getInt("on_hand"), rs.getInt("reserved")))
                .single();
    }
}
