package com.merchantcommerce.platform.payment;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

import com.merchantcommerce.platform.payment.api.WebhookSecret;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class PaymentConfig {

    private static final Logger log = LoggerFactory.getLogger(PaymentConfig.class);

    /**
     * With no configured secret, a random one is made at start-up. That is safe for the simulator,
     * which runs in the same process and signs with the same bean, and it means no default secret
     * ever exists in the code or config. A real provider's secret would be required configuration.
     */
    @Bean
    WebhookSecret webhookSecret(@Value("${app.payments.webhook-secret:}") String configured) {
        if (!configured.isBlank()) {
            return new WebhookSecret(configured.getBytes(StandardCharsets.UTF_8));
        }
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        log.info("No app.payments.webhook-secret configured: using a random per-process secret (fine for the simulator)");
        return new WebhookSecret(random);
    }
}
