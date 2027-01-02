package com.merchantcommerce.platform.order;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.merchantcommerce.platform.order.api.OrderStatistics;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class OrderStatisticsService implements OrderStatistics {

    private final JdbcClient jdbc;
    private final Clock clock;

    OrderStatisticsService(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public Overview overview(ZoneId zone, int days) {
        LocalDate today = LocalDate.now(clock.withZone(zone));
        LocalDate first = today.minusDays(days - 1L);

        // Group by the calendar day in the marketplace's time zone, not in UTC.
        Map<LocalDate, long[]> byDay = new HashMap<>();
        jdbc.sql("""
                SELECT (funded_at AT TIME ZONE :zone)::date AS day, count(*) AS orders, sum(total_paise) AS value
                FROM order_customer_order
                WHERE funded_at >= :from AND NOT sample
                GROUP BY 1
                """)
            .param("zone", zone.getId())
            .param("from", Timestamp.from(first.atStartOfDay(zone).toInstant()))
            .query(rs -> {
                byDay.put(rs.getObject("day", LocalDate.class), new long[] {rs.getLong("orders"), rs.getLong("value")});
            });
        List<DailyTotal> daily = new ArrayList<>(days);
        for (LocalDate day = first; !day.isAfter(today); day = day.plusDays(1)) {
            long[] totals = byDay.getOrDefault(day, new long[2]);
            daily.add(new DailyTotal(day, totals[0], totals[1]));
        }
        return new Overview(daily,
                countByStatus("SELECT status, count(*) AS n FROM order_customer_order WHERE NOT sample GROUP BY status"),
                countByStatus("""
                        SELECT m.status, count(*) AS n
                        FROM order_merchant_order m JOIN order_customer_order c ON c.id = m.customer_order_id
                        WHERE NOT c.sample GROUP BY m.status
                        """));
    }

    private Map<String, Long> countByStatus(String query) {
        Map<String, Long> counts = new TreeMap<>();
        jdbc.sql(query).query(rs -> {
            counts.put(rs.getString("status"), rs.getLong("n"));
        });
        return counts;
    }
}
