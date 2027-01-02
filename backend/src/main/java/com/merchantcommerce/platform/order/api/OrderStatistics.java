package com.merchantcommerce.platform.order.api;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

/** Read-only order figures for the admin dashboard. */
public interface OrderStatistics {

    /**
     * Paid orders per calendar day in {@code zone}, oldest first, ending today, with days that had no
     * paid orders included as zero. A paid order counts on the day it was funded (its payment captured);
     * its value is what the customer paid, before any refund. The support demo's prepared orders don't count.
     */
    Overview overview(ZoneId zone, int days);

    record Overview(List<DailyTotal> daily, Map<String, Long> customerOrdersByStatus,
                    Map<String, Long> merchantOrdersByStatus) {
    }

    record DailyTotal(LocalDate date, long paidOrders, long paidValuePaise) {
    }
}
