package com.paranoia.distributed;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile("api")
class InfrastructureMetrics {
    private final RabbitTemplate rabbit;
    private final JdbcTemplate db;
    private final PlatformMetrics metrics;
    private final AtomicInteger jobsReady = new AtomicInteger();
    private final AtomicInteger deadReady = new AtomicInteger();
    private final AtomicLong pendingOutbox = new AtomicLong();

    InfrastructureMetrics(RabbitTemplate rabbit, JdbcTemplate db, PlatformMetrics metrics) {
        this.rabbit = rabbit;
        this.db = db;
        this.metrics = metrics;
        metrics.registry().gauge("paranoia.rabbitmq.queue.ready", java.util.List.of(
            io.micrometer.core.instrument.Tag.of("queue", MessagingConfig.QUEUE)), jobsReady);
        metrics.registry().gauge("paranoia.rabbitmq.queue.ready", java.util.List.of(
            io.micrometer.core.instrument.Tag.of("queue", MessagingConfig.DLQ)), deadReady);
        metrics.registry().gauge("paranoia.outbox.pending", pendingOutbox);
    }

    @Scheduled(fixedDelayString = "${paranoia.metrics.poll-ms:5000}")
    void collectInfrastructureGauges() {
        try {
            updateQueue(MessagingConfig.QUEUE, jobsReady);
            updateQueue(MessagingConfig.DLQ, deadReady);
            Long count = db.queryForObject("SELECT count(*) FROM outbox_event WHERE published_at IS NULL", Long.class);
            pendingOutbox.set(count == null ? 0 : count);
        } catch (RuntimeException unavailable) {
            metrics.registry().counter("paranoia.metrics.collector.failures").increment();
        }
    }

    private void updateQueue(String queue, AtomicInteger value) {
        var declaration = rabbit.execute(channel -> channel.queueDeclarePassive(queue));
        if (declaration != null) value.set(declaration.getMessageCount());
    }
}
