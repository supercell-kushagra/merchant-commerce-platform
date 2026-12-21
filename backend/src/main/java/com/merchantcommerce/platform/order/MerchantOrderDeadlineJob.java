package com.merchantcommerce.platform.order;

import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * PRD AC16: merchant orders still undecided at their deadline are rejected automatically, with a full
 * refund obligation and their stock returned. One merchant order per transaction.
 */
@Component
class MerchantOrderDeadlineJob {

    private static final Logger log = LoggerFactory.getLogger(MerchantOrderDeadlineJob.class);

    private final MerchantOrderService orders;

    MerchantOrderDeadlineJob(MerchantOrderService orders) {
        this.orders = orders;
    }

    @Scheduled(fixedDelayString = "${app.orders.decision-deadline-check-interval:PT30S}",
               initialDelayString = "${app.orders.decision-deadline-initial-delay:PT15S}")
    void rejectOverdue() {
        for (UUID id : orders.dueForDeadlineRejection(100)) {
            try {
                if (orders.rejectIfDeadlinePassed(id)) {
                    log.info("Merchant order {} rejected: no decision by its deadline", id);
                }
            } catch (RuntimeException e) {
                log.error("Could not apply the deadline to merchant order {}; will retry", id, e);
            }
        }
    }
}
