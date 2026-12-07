package com.paranoia.distributed;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Profile("api")
class OutboxPublisher {
    private final JdbcTemplate db;
    private final RabbitTemplate rabbit;
    private final PlatformMetrics metrics;
    OutboxPublisher(JdbcTemplate db, RabbitTemplate rabbit, PlatformMetrics metrics) {
        this.db = db;
        this.rabbit = rabbit;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelayString = "${paranoia.outbox.poll-ms:1000}")
    @Transactional
    public void publish() {
        List<Map<String, Object>> events = db.queryForList(
            "SELECT id,job_id,payload,publish_attempts FROM outbox_event " +
            "WHERE published_at IS NULL AND available_at<=now() ORDER BY created_at LIMIT 5 FOR UPDATE SKIP LOCKED");
        for (Map<String, Object> event : events) {
            UUID id = (UUID) event.get("id");
            UUID jobId = (UUID) event.get("job_id");
            try {
                Message message = MessageBuilder.withBody(((String) event.get("payload")).getBytes(StandardCharsets.UTF_8))
                    .setContentType("application/json").setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                    .setCorrelationId(id.toString()).setMessageId(id.toString()).build();
                CorrelationData correlation = new CorrelationData(id.toString());
                rabbit.send(MessagingConfig.EXCHANGE, MessagingConfig.ROUTE, message, correlation);
                var confirm = correlation.getFuture().get(5, TimeUnit.SECONDS);
                if (!confirm.isAck() || correlation.getReturned() != null)
                    throw new IllegalStateException("Broker did not route and confirm event " + id);
                db.update("UPDATE outbox_event SET published_at=now(),last_publish_error=NULL WHERE id=?", id);
                db.update("UPDATE analysis_job SET status='QUEUED',updated_at=now() " +
                    "WHERE id=? AND status IN ('RETRY_PENDING','QUEUED')", jobId);
                metrics.outboxPublished();
            } catch (Exception publishFailure) {
                metrics.outboxFailure();
                int attempts = ((Number) event.get("publish_attempts")).intValue() + 1;
                long delay = Math.min(300L, 1L << Math.min(attempts, 8));
                String reason = publishFailure.getClass().getSimpleName() + ": " + publishFailure.getMessage();
                if (reason.length() > 500) reason = reason.substring(0, 500);
                db.update("UPDATE outbox_event SET publish_attempts=publish_attempts+1,last_publish_error=?," +
                    "available_at=now() + (? * interval '1 second') WHERE id=?", reason, delay, id);
            }
        }
    }
}
