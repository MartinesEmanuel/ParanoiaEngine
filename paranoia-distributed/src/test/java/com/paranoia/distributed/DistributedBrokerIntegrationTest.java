package com.paranoia.distributed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paranoia.engine.model.FragilidadePoint;
import com.paranoia.engine.service.JavaParserAnaliseService;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Binding.DestinationType;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.context.annotation.Import;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles({"api", "worker"})
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "spring.rabbitmq.listener.simple.concurrency=2")
@Import(DistributedBrokerIntegrationTest.TestOverrides.class)
class DistributedBrokerIntegrationTest {
    private static final Path SOURCE_ROOT = Path.of(System.getProperty("user.dir"))
        .getParent().resolve("paranoia-engine/src/test/resources").toAbsolutePath().normalize();

    @Container static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");
    @Container static final RabbitMQContainer rabbit = new RabbitMQContainer(
        DockerImageName.parse("rabbitmq:3.13-alpine").asCompatibleSubstituteFor("rabbitmq"));

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.rabbitmq.host", rabbit::getHost);
        registry.add("spring.rabbitmq.port", rabbit::getAmqpPort);
        registry.add("spring.rabbitmq.username", rabbit::getAdminUsername);
        registry.add("spring.rabbitmq.password", rabbit::getAdminPassword);
        registry.add("paranoia.source-root", () -> SOURCE_ROOT.toString());
        registry.add("paranoia.recovery.poll-ms", () -> "1000");
        registry.add("paranoia.outbox.poll-ms", () -> "100");
    }

    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate db;
    @Autowired RabbitTemplate rabbitTemplate;
    @Autowired RabbitAdmin rabbitAdmin;
    @Autowired ObjectMapper json;
    @Autowired TestControls controls;

    @BeforeEach
    void clearControls() {
        controls.reset();
    }

    @Test
    void duplicateDeliveryAndCrashAfterCommitAreIdempotent() throws Exception {
        controls.failAfterCommitOnce.set(true);
        UUID jobId = createJob();
        awaitCompleted(jobId);
        assertThat(attempts(jobId)).isEqualTo(1);
        assertThat(findings(jobId)).isEqualTo(9);

        String payload = json.writeValueAsString(Map.of("version", 1, "jobId", jobId.toString()));
        rabbitTemplate.convertAndSend(MessagingConfig.EXCHANGE, MessagingConfig.ROUTE, payload);
        rabbitTemplate.convertAndSend(MessagingConfig.EXCHANGE, MessagingConfig.ROUTE, payload);
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
            assertThat(queueCount(MessagingConfig.QUEUE)).isZero());
        assertThat(findings(jobId)).isEqualTo(9);
        assertThat(attempts(jobId)).isEqualTo(1);
    }

    @Test
    void concurrentDuplicateCannotClaimTheSameJobTwice() throws Exception {
        controls.analysisEntered = new CountDownLatch(1);
        controls.releaseAnalysis = new CountDownLatch(1);
        UUID jobId = createJob();
        assertThat(controls.analysisEntered.await(10, TimeUnit.SECONDS)).isTrue();
        String payload = json.writeValueAsString(Map.of("version", 1, "jobId", jobId.toString()));
        rabbitTemplate.convertAndSend(MessagingConfig.EXCHANGE, MessagingConfig.ROUTE, payload);
        rabbitTemplate.convertAndSend(MessagingConfig.EXCHANGE, MessagingConfig.ROUTE, payload);
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
            assertThat(queueCount(MessagingConfig.QUEUE)).isZero());
        assertThat(controls.analysisCalls.get()).isEqualTo(1);
        controls.releaseAnalysis.countDown();
        awaitCompleted(jobId);
        assertThat(attempts(jobId)).isEqualTo(1);
        assertThat(findings(jobId)).isEqualTo(9);
    }

    @Test
    void invalidMessageAndExhaustedRetryAreDeadLettered() throws Exception {
        rabbitTemplate.send(MessagingConfig.EXCHANGE, MessagingConfig.ROUTE,
            new org.springframework.amqp.core.Message("not-json".getBytes(),
                new org.springframework.amqp.core.MessageProperties()));
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
            assertThat(queueCount(MessagingConfig.DLQ)).isGreaterThanOrEqualTo(1));

        controls.transientFailures.set(JobStore.MAX_ATTEMPTS);
        UUID jobId = createJob();
        try {
            await().atMost(Duration.ofSeconds(45)).untilAsserted(() -> assertThat(status(jobId)).isEqualTo("FAILED"));
        } catch (org.awaitility.core.ConditionTimeoutException timeout) {
            throw new AssertionError("exhaustion stalled: status=" + status(jobId) +
                " attempts=" + attempts(jobId) + " analyses=" + controls.analysisCalls.get() +
                " jobsReady=" + queueCount(MessagingConfig.QUEUE) + " dlq=" + queueCount(MessagingConfig.DLQ) +
                " brokerQueues=" + brokerQueueState() +
                " outbox=" + db.queryForList("SELECT published_at,publish_attempts,available_at " +
                    "FROM outbox_event WHERE job_id=? ORDER BY created_at", jobId), timeout);
        }
        assertThat(attempts(jobId)).isEqualTo(JobStore.MAX_ATTEMPTS);
        assertThat(findings(jobId)).isZero();
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
            assertThat(queueCount(MessagingConfig.DLQ)).isGreaterThanOrEqualTo(2));
    }

    @Test
    void cancellationDuringAnalysisWinsWithoutPersistingPartialFindings() throws Exception {
        controls.analysisEntered = new CountDownLatch(1);
        controls.releaseAnalysis = new CountDownLatch(1);
        UUID jobId = createJob();
        assertThat(controls.analysisEntered.await(10, TimeUnit.SECONDS)).isTrue();
        var response = http.postForEntity("/api/v1/analyses/{id}/cancel", null, Void.class, jobId);
        assertThat(response.getStatusCode().value()).isEqualTo(204);
        controls.releaseAnalysis.countDown();
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
            assertThat(status(jobId)).isEqualTo("CANCELLED"));
        assertThat(findings(jobId)).isZero();
        assertThat(db.queryForObject("SELECT outcome FROM job_attempt WHERE job_id=? AND attempt=1", String.class, jobId))
            .isEqualTo("CANCELLED");
    }

    @Test
    void outboxRetriesUnroutablePublicationAndRecoversAfterBindingReturns() {
        Binding binding = new Binding(MessagingConfig.QUEUE, DestinationType.QUEUE,
            MessagingConfig.EXCHANGE, MessagingConfig.ROUTE, null);
        rabbitAdmin.removeBinding(binding);
        UUID jobId = createJob();
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
            assertThat(db.queryForObject("SELECT publish_attempts FROM outbox_event WHERE job_id=?", Integer.class, jobId))
                .isGreaterThan(0));
        assertThat(db.queryForObject("SELECT published_at FROM outbox_event WHERE job_id=?", Object.class, jobId)).isNull();
        rabbitAdmin.declareBinding(binding);
        awaitCompleted(jobId);
        assertThat(findings(jobId)).isEqualTo(9);
        assertThat(db.queryForObject("SELECT published_at IS NOT NULL FROM outbox_event WHERE job_id=?", Boolean.class, jobId))
            .isTrue();
    }

    private UUID createJob() {
        var response = http.postForEntity("/api/v1/analyses", Map.of("path", "fixtures"), Map.class);
        assertThat(response.getStatusCode().value()).isEqualTo(202);
        return UUID.fromString((String) response.getBody().get("id"));
    }

    private void awaitCompleted(UUID id) {
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(status(id)).isEqualTo("COMPLETED"));
    }

    private String status(UUID id) {
        return db.queryForObject("SELECT status FROM analysis_job WHERE id=?", String.class, id);
    }

    private int attempts(UUID id) {
        return db.queryForObject("SELECT attempts FROM analysis_job WHERE id=?", Integer.class, id);
    }

    private int findings(UUID id) {
        return db.queryForObject("SELECT count(*) FROM finding WHERE job_id=?", Integer.class, id);
    }

    private int queueCount(String queue) {
        var properties = rabbitAdmin.getQueueProperties(queue);
        return properties == null ? 0 : (Integer) properties.get(RabbitAdmin.QUEUE_MESSAGE_COUNT);
    }

    private String brokerQueueState() {
        try {
            var result = rabbit.execInContainer("rabbitmqctl", "list_queues", "-q", "name",
                "messages_ready", "messages_unacknowledged", "consumers");
            return result.getStdout().replace('\n', ';').trim();
        } catch (Exception unavailable) {
            return unavailable.getClass().getSimpleName();
        }
    }

    @TestConfiguration
    static class TestOverrides {
        @Bean TestControls testControls() { return new TestControls(); }
        @Bean @Primary SourceAnalysis integrationSourceAnalysis(TestControls controls) { return controls::analyze; }
        @Bean @Primary AfterAnalysisCommitHook failAfterCommitHook(TestControls controls) { return controls::afterCommit; }
    }

    static final class TestControls {
        final AtomicBoolean failAfterCommitOnce = new AtomicBoolean();
        final AtomicInteger transientFailures = new AtomicInteger();
        final AtomicInteger analysisCalls = new AtomicInteger();
        volatile CountDownLatch analysisEntered;
        volatile CountDownLatch releaseAnalysis;
        private final JavaParserAnaliseService delegate = new JavaParserAnaliseService();

        void reset() {
            failAfterCommitOnce.set(false);
            transientFailures.set(0);
            analysisCalls.set(0);
            analysisEntered = null;
            releaseAnalysis = null;
        }

        public List<FragilidadePoint> analyze(Path path) throws Exception {
            analysisCalls.incrementAndGet();
            CountDownLatch entered = analysisEntered;
            CountDownLatch release = releaseAnalysis;
            if (entered != null) entered.countDown();
            if (release != null && !release.await(10, TimeUnit.SECONDS)) throw new IOException("test analysis gate timed out");
            if (transientFailures.getAndUpdate(value -> Math.max(0, value - 1)) > 0)
                throw new IOException("injected transient read failure");
            return delegate.analisar(path.toString());
        }

        public void afterCommit(UUID jobId, int attempt) throws Exception {
            if (failAfterCommitOnce.compareAndSet(true, false)) throw new IOException("injected failure before ACK");
        }
    }
}
