package com.merchantcommerce.platform.outbox.api;

import java.time.Instant;
import java.util.UUID;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What every event on Kafka looks like (ARCHITECTURE §6). JSON; new fields may be added, and readers
 * ignore fields they don't know. A breaking change would get a new schemaVersion or topic.
 */
public record EventEnvelope(UUID eventId, String eventType, int schemaVersion, String aggregateType, UUID aggregateId,
                            Instant occurredAt, JsonNode payload) {

    /**
     * @throws IllegalArgumentException for a message that isn't a valid envelope. Consumers don't retry
     *         that: it goes straight to the dead-letter topic.
     */
    public static EventEnvelope parse(JsonMapper json, String message) {
        JsonNode root = json.readTree(message);
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("Not an event envelope");
        }
        try {
            return new EventEnvelope(UUID.fromString(required(root, "eventId").asString()), required(root, "eventType").asString(),
                    required(root, "schemaVersion").asInt(), required(root, "aggregateType").asString(),
                    UUID.fromString(required(root, "aggregateId").asString()),
                    Instant.parse(required(root, "occurredAt").asString()), required(root, "payload"));
        } catch (java.time.format.DateTimeParseException e) {
            throw new IllegalArgumentException("Bad occurredAt in event envelope", e);
        }
    }

    public UUID uuid(String field) {
        JsonNode value = payload.get(field);
        return value == null || value.isNull() ? null : UUID.fromString(value.asString());
    }

    private static JsonNode required(JsonNode root, String field) {
        JsonNode value = root.get(field);
        if (value == null || value.isNull()) {
            throw new IllegalArgumentException("Event envelope is missing " + field);
        }
        return value;
    }
}
