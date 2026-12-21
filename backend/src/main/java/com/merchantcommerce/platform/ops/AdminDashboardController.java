package com.merchantcommerce.platform.ops;

import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import com.merchantcommerce.platform.merchant.api.MerchantDirectory;
import com.merchantcommerce.platform.merchant.api.MerchantStatus;
import com.merchantcommerce.platform.order.api.OrderStatistics;
import com.merchantcommerce.platform.order.api.OrderStatistics.DailyTotal;
import com.merchantcommerce.platform.outbox.api.EventPipeline;
import com.merchantcommerce.platform.outbox.api.EventPipeline.PipelineHealth;
import com.merchantcommerce.platform.payment.api.PaymentMonitoring;
import com.merchantcommerce.platform.payment.api.PaymentMonitoring.PaymentHealth;
import com.merchantcommerce.platform.refund.api.RefundMonitoring;
import com.merchantcommerce.platform.refund.api.RefundMonitoring.RefundHealth;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The admin home page in one request. Read-only: it asks each module for its own figures through that
 * module's API and owns no data. Days are calendar days in India (the marketplace's currency is INR).
 */
@RestController
class AdminDashboardController {

    static final ZoneId MARKET_ZONE = ZoneId.of("Asia/Kolkata");
    static final int DAYS = 14;

    private final OrderStatistics orders;
    private final MerchantDirectory merchants;
    private final PaymentMonitoring payments;
    private final RefundMonitoring refunds;
    private final EventPipeline events;

    AdminDashboardController(OrderStatistics orders, MerchantDirectory merchants, PaymentMonitoring payments,
                             RefundMonitoring refunds, EventPipeline events) {
        this.orders = orders;
        this.merchants = merchants;
        this.payments = payments;
        this.refunds = refunds;
        this.events = events;
    }

    record Dashboard(String timeZone, List<DailyTotal> daily, Map<String, Long> customerOrders,
                     Map<String, Long> merchantOrders, Map<MerchantStatus, Long> stores, PaymentHealth payments,
                     RefundHealth refunds, PipelineHealth events) {
    }

    @GetMapping("/api/admin/dashboard")
    Dashboard dashboard() {
        OrderStatistics.Overview overview = orders.overview(MARKET_ZONE, DAYS);
        return new Dashboard(MARKET_ZONE.getId(), overview.daily(), overview.customerOrdersByStatus(),
                overview.merchantOrdersByStatus(), merchants.countByStatus(), payments.health(), refunds.health(),
                events.health());
    }
}
