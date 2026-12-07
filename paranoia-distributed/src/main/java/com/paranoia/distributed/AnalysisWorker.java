package com.paranoia.distributed;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.javaparser.ParseProblemException;
import com.paranoia.engine.model.FragilidadePoint;
import com.rabbitmq.client.Channel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.UUID;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("worker")
class AnalysisWorker {
    private final JobStore store;
    private final ObjectMapper json;
    private final Path root;
    private final SourceAnalysis analyzer;
    private final AfterAnalysisCommitHook afterCommitHook;
    private final PlatformMetrics metrics;

    AnalysisWorker(JobStore store, ObjectMapper json, @Value("${paranoia.source-root}") String root,
                   SourceAnalysis analyzer, AfterAnalysisCommitHook afterCommitHook, PlatformMetrics metrics) {
        this.store = store;
        this.json = json;
        this.root = Path.of(root).toAbsolutePath().normalize();
        this.analyzer = analyzer;
        this.afterCommitHook = afterCommitHook;
        this.metrics = metrics;
    }

    @RabbitListener(queues = MessagingConfig.QUEUE)
    public void receive(Message message, Channel channel) throws Exception {
        long tag = message.getMessageProperties().getDeliveryTag();
        if (message.getMessageProperties().isRedelivered()) metrics.redelivery();
        UUID id;
        try {
            JsonNode data = json.readTree(message.getBody());
            int version = data.path("version").asInt(-1);
            if ((version != 1 && version != 2) || !data.path("jobId").isTextual())
                throw new IllegalArgumentException("Unsupported message contract");
            id = UUID.fromString(data.path("jobId").asText());
        } catch (Exception invalid) {
            channel.basicReject(tag, false);
            return;
        }

        try {
            if (!store.exists(id)) {
                channel.basicReject(tag, false);
                return;
            }
            int attempt = store.claim(id);
            if (attempt == 0) {
                channel.basicAck(tag, false);
                return;
            }

            java.util.List<FragilidadePoint> findings;
            try {
                String relative = (String) store.get(id).get("source_path");
                Path path = root.resolve(relative).normalize();
                if (!path.startsWith(root) || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
                    || !path.toRealPath().startsWith(root.toRealPath()))
                    throw new IllegalArgumentException("Invalid source directory");
                findings = analyzer.analyze(path);
            } catch (Exception analysisFailure) {
                boolean retryScheduled = store.fail(id, attempt, safeReason(analysisFailure), isTransient(analysisFailure));
                String status = (String) store.get(id).get("status");
                if (retryScheduled || !status.equals("FAILED")) channel.basicAck(tag, false);
                else channel.basicReject(tag, false);
                return;
            }
            // Commit happens in JobStore before this hook. If the process/channel fails here,
            // RabbitMQ redelivers and the status/attempt fencing makes the duplicate a no-op.
            store.complete(id, attempt, findings);
            afterCommitHook.afterCommit(id, attempt);
            channel.basicAck(tag, false);
        } catch (Exception infrastructureFailure) {
            // Quorum queue delivery-limit moves repeated infrastructure failures to the DLQ.
            channel.basicNack(tag, false, true);
        }
    }

    private static boolean isTransient(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof IllegalArgumentException || cause instanceof ParseProblemException) return false;
            if (cause instanceof IOException) return true;
        }
        return false;
    }

    private static String safeReason(Throwable failure) {
        String message = failure.getMessage();
        return failure.getClass().getSimpleName() + (message == null ? "" : ": " + message);
    }
}
