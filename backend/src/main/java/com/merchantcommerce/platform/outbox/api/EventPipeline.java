package com.merchantcommerce.platform.outbox.api;

/** Read-only event pipeline figures for the admin dashboard. */
public interface EventPipeline {

    /**
     * @param backlog      outbox events not yet published to Kafka
     * @param failing      unpublished events whose last publish attempt failed
     * @param deadLetters  messages consumers gave up on
     */
    record PipelineHealth(long backlog, long failing, long deadLetters) {
    }

    PipelineHealth health();
}
