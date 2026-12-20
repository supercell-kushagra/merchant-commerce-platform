package com.merchantcommerce.platform.common.scheduling;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Turns on {@code @Scheduled} background jobs (e.g. expiring unpaid orders). */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
class SchedulingConfig {
}
