package com.merchantcommerce.platform.common.retry;

import java.time.Duration;
import java.util.random.RandomGenerator;

/**
 * Exponential backoff with jitter, for payment reconciliation and refund retries: base × 2^tries, capped, then a random point in
 * the upper half ("equal jitter"). Doubling stops us hammering a provider that is struggling; jitter
 * stops many attempts from all retrying in the same second after an outage.
 *
 * <p>Callers pass {@code ThreadLocalRandom.current()}. Not {@code RandomGenerator.getDefault()}: its
 * algorithm lives in the {@code jdk.random} module, which the production JRE image does not include
 * (Bug 5 in the handbook; an ArchUnit rule now forbids it).
 */
public final class Backoff {

    private Backoff() {
    }

    public static Duration next(int tries, Duration base, Duration cap, RandomGenerator random) {
        long exponential = base.toMillis() << Math.min(tries, 20);
        long capped = Math.min(cap.toMillis(), exponential);
        long half = capped / 2;
        return Duration.ofMillis(half + random.nextLong(half + 1));
    }
}
