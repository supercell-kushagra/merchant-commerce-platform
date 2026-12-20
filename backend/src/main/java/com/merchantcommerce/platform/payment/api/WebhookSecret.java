package com.merchantcommerce.platform.payment.api;

/**
 * The shared secret that signs provider webhooks. With a real provider, the provider issues it and it
 * is stored as a deployment secret. The simulator reads it from here because it plays the provider.
 */
public record WebhookSecret(byte[] value) {
}
