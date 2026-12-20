package com.merchantcommerce.platform.order;

import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Every 30 seconds, expires checkouts whose payment window has passed. Each order runs in its own
 * transaction, so one failing order does not block the rest. If the server was down, overdue orders
 * are simply picked up on the next run after start-up.
 */
@Component
class OrderExpiryJob {

    private static final Logger log = LoggerFactory.getLogger(OrderExpiryJob.class);
    private static final int BATCH_SIZE = 100;

    private final OrderExpiryService expiry;

    OrderExpiryJob(OrderExpiryService expiry) {
        this.expiry = expiry;
    }

    @Scheduled(fixedDelayString = "${app.orders.expiry-check-interval:PT30S}", initialDelayString = "${app.orders.expiry-initial-delay:PT10S}")
    void expireDueOrders() {
        for (UUID orderId : expiry.dueOrderIds(BATCH_SIZE)) {
            try {
                if (expiry.expire(orderId)) {
                    log.info("Expired unpaid order {}", orderId);
                }
            } catch (RuntimeException e) {
                log.error("Could not expire order {}; will retry on the next run", orderId, e);
            }
        }
    }
}
