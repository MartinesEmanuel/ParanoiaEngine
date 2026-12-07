package com.paranoia.distributed;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import org.springframework.stereotype.Component;

@Component
class PlatformMetrics {
    private final MeterRegistry registry;
    private final Counter jobsCreated;
    private final Counter jobsCompleted;
    private final Counter jobsFailed;
    private final Counter jobsCancelled;
    private final Counter retriesScheduled;
    private final Counter jobsRecovered;
    private final Counter duplicateClaims;
    private final Counter redeliveries;
    private final Counter outboxPublished;
    private final Counter outboxFailures;
    private final Timer queueWait;

    PlatformMetrics(MeterRegistry registry) {
        this.registry = registry;
        jobsCreated = registry.counter("paranoia.jobs.created");
        jobsCompleted = registry.counter("paranoia.jobs.completed");
        jobsFailed = registry.counter("paranoia.jobs.failed");
        jobsCancelled = registry.counter("paranoia.jobs.cancelled");
        retriesScheduled = registry.counter("paranoia.jobs.retries");
        jobsRecovered = registry.counter("paranoia.jobs.recovered");
        duplicateClaims = registry.counter("paranoia.messages.duplicate_claims");
        redeliveries = registry.counter("paranoia.messages.redeliveries");
        outboxPublished = registry.counter("paranoia.outbox.published");
        outboxFailures = registry.counter("paranoia.outbox.publish_failures");
        queueWait = Timer.builder("paranoia.jobs.queue_wait").publishPercentileHistogram().register(registry);
    }

    void jobCreated() { jobsCreated.increment(); }
    void jobCompleted() { jobsCompleted.increment(); }
    void jobFailed() { jobsFailed.increment(); }
    void jobCancelled() { jobsCancelled.increment(); }
    void retryScheduled() { retriesScheduled.increment(); }
    void jobRecovered() { jobsRecovered.increment(); }
    void duplicateClaim() { duplicateClaims.increment(); }
    void redelivery() { redeliveries.increment(); }
    void outboxPublished() { outboxPublished.increment(); }
    void outboxFailure() { outboxFailures.increment(); }
    void queueWait(Duration duration) { if (!duration.isNegative()) queueWait.record(duration); }
    MeterRegistry registry() { return registry; }
}
