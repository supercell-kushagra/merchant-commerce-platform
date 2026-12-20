package com.merchantcommerce.platform.payment.api;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Webhook signatures, in the style real providers use: header {@code t=<unix seconds>,v1=<hex>},
 * where v1 = HMAC-SHA256(secret, "<t>.<raw body>"). The timestamp is signed too, so an old
 * captured webhook can't be replayed later with a fresh timestamp.
 */
public final class WebhookSignature {

    public static final String HEADER = "X-Payment-Signature";

    private WebhookSignature() {
    }

    public static String header(byte[] secret, long epochSeconds, String body) {
        return "t=" + epochSeconds + ",v1=" + hmac(secret, epochSeconds + "." + body);
    }

    /** @return the signed timestamp, or -1 if the header is malformed or the signature is wrong */
    public static long verify(byte[] secret, String header, String body) {
        if (header == null) {
            return -1;
        }
        long timestamp = -1;
        String signature = null;
        for (String part : header.split(",")) {
            String[] kv = part.trim().split("=", 2);
            if (kv.length != 2) {
                return -1;
            }
            if (kv[0].equals("t")) {
                try {
                    timestamp = Long.parseLong(kv[1]);
                } catch (NumberFormatException e) {
                    return -1;
                }
            } else if (kv[0].equals("v1")) {
                signature = kv[1];
            }
        }
        if (timestamp < 0 || signature == null) {
            return -1;
        }
        byte[] expected = hmac(secret, timestamp + "." + body).getBytes(StandardCharsets.US_ASCII);
        // Constant-time comparison: the time taken must not reveal how many characters matched.
        return MessageDigest.isEqual(expected, signature.getBytes(StandardCharsets.US_ASCII)) ? timestamp : -1;
    }

    private static String hmac(byte[] secret, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }
}
