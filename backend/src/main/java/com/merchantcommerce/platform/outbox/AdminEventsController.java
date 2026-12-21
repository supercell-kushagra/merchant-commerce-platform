package com.merchantcommerce.platform.outbox;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** ADMIN role only ({@code /api/admin/**} in SecurityConfig): the event pipeline's health. Read-only. */
@RestController
@RequestMapping("/api/admin/events")
class AdminEventsController {

    private final EventHealth health;

    AdminEventsController(EventHealth health) {
        this.health = health;
    }

    @GetMapping
    EventHealth.Summary summary() {
        return health.summary();
    }
}
