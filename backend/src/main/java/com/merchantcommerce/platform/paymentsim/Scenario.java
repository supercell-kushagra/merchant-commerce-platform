package com.merchantcommerce.platform.paymentsim;

/**
 * Test card numbers decide how the simulated provider behaves, like the test cards real providers
 * publish. The card number is input to the provider; the OUTCOME still only reaches the platform
 * through a signed webhook or a status query, never from the browser.
 */
enum Scenario {
    /** 4242 4242 4242 4242: captured, webhook after a short delay. */
    SUCCESS,
    /** 4000 0000 0000 0002: declined, failure webhook. */
    DECLINE,
    /** 4000 0000 0000 0119: captured at the provider, but our call times out and no webhook comes. */
    TIMEOUT,
    /** 4000 0000 0000 0259: captured; the webhook is delivered twice, then a stray failure arrives. */
    DUPLICATE_EVENTS,
    /** 4000 0000 0000 9995: the provider never finishes; stays pending, no webhook. */
    NO_RESPONSE,
    /** 4000 0000 0000 0077: captured like SUCCESS; the first refund of it fails, later ones succeed. */
    REFUND_FAILS_ONCE,
    /** 4000 0000 0000 5126: captured like SUCCESS; the first refund goes through but the reply times out. */
    REFUND_TIMEOUT,
    /** 4000 0000 0000 3063: captured like SUCCESS; every refund of it is declined. */
    REFUND_DECLINED;

    static Scenario forCard(String cardNumber) {
        return switch (cardNumber) {
            case "4242424242424242" -> SUCCESS;
            case "4000000000000119" -> TIMEOUT;
            case "4000000000000259" -> DUPLICATE_EVENTS;
            case "4000000000009995" -> NO_RESPONSE;
            case "4000000000000077" -> REFUND_FAILS_ONCE;
            case "4000000000005126" -> REFUND_TIMEOUT;
            case "4000000000003063" -> REFUND_DECLINED;
            default -> DECLINE; // includes 4000000000000002 and any unknown number
        };
    }
}
