package com.merchantcommerce.platform;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Entry point of the modular monolith. Each top-level package under this one is a business
 * module (identity, catalog, inventory, order, ...) except {@code common}, which holds shared
 * infrastructure with no business rules. Module dependency rules are enforced by ArchitectureTest.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class PlatformApplication {

    public static void main(String[] args) {
        SpringApplication.run(PlatformApplication.class, args);
    }
}
