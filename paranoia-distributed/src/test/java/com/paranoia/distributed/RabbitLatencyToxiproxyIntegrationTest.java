package com.paranoia.distributed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import eu.rekawek.toxiproxy.model.ToxicDirection;
import eu.rekawek.toxiproxy.model.toxic.Latency;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.containers.ToxiproxyContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * Toxiproxy Experiment D — slow broker (latency injection, not an outage).
 *
 * Hypothesis: a slow dependency must degrade latency, not correctness. Jobs
 * still complete exactly once, the scheduled outbox publisher keeps running
 * (Experiment B showed a blocked scheduler thread stalling publication), and
 * removing the injected latency restores normal operation.
 */
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles({"api", "worker"})
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RabbitLatencyToxiproxyIntegrationTest {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory
        .getLogger(RabbitLatencyToxiproxyIntegrationTest.class);
    private static final Path SOURCE_ROOT = Path.of(System.getProperty("user.dir"))
        .getParent().resolve("paranoia-engine/src/test/resources").toAbsolutePath().normalize();
    private static final Network NETWORK = Network.newNetwork();
    /** One-way delay per direction; round trip through the proxy = 1 s. */
    private static final long LATENCY_MS = 500;

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    static final RabbitMQContainer rabbit = new RabbitMQContainer(
        DockerImageName.parse("rabbitmq:3.13-alpine").asCompatibleSubstituteFor("rabbitmq"))
        .withNetwork(NETWORK).withNetworkAliases("rabbit-broker");

    @Container
    static final ToxiproxyContainer toxiproxy = new ToxiproxyContainer(
        DockerImageName.parse("ghcr.io/shopify/toxiproxy:2.5.0")).withNetwork(NETWORK);

    static ToxiproxyContainer.ContainerProxy proxy;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        proxy = toxiproxy.getProxy("rabbit-broker", 5672);
        registry.add("spring.rabbitmq.host", toxiproxy::getHost);
        registry.add("spring.rabbitmq.port", () -> proxy.getProxyPort());
        registry.add("spring.rabbitmq.username", rabbit::getAdminUsername);
        registry.add("spring.rabbitmq.password", rabbit::getAdminPassword);
        registry.add("spring.rabbitmq.connection-timeout", () -> "5s");
        // Every RPC under the injected latency must stay inside this bound so
        // scheduled tasks keep cycling instead of pinning their threads.
        registry.add("spring.rabbitmq.channel-rpc-timeout", () -> "5s");
        registry.add("paranoia.source-root", () -> SOURCE_ROOT.toString());
        registry.add("paranoia.recovery.poll-ms", () -> "1000");
        registry.add("paranoia.outbox.poll-ms", () -> "100");
    }

    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate db;
    @Autowired RabbitAdmin rabbitAdmin;

    @Test
    void slowBrokerDegradesLatencyWithoutLosingOrDuplicatingJobs() throws Exception {
        // Warm-up (JIT, fixture loading) — not measured.
        UUID warmup = createJob();
        awaitCompleted(warmup);
        assertThat(findings(warmup)).isEqualTo(9);
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(queueCount()).isZero());

        Measured baseline = measuredJob();
        assertThat(baseline.millis()).isPositive();

        // Slow the broker path in both directions instead of cutting it.
        Latency upstream = proxy.toxics().latency(
            "broker-latency-up", ToxicDirection.UPSTREAM, LATENCY_MS);
        Latency downstream = proxy.toxics().latency(
            "broker-latency-down", ToxicDirection.DOWNSTREAM, LATENCY_MS);
        try {
            assertThat(proxy.toxics().getAll()).hasSize(2);

            // Job under sustained latency: correct exactly-once processing, and
            // the outbox publisher (a @Scheduled task) must have kept running —
            // the Experiment B starvation would leave this job QUEUED forever.
            Measured slowRun = measuredJob();
            UUID slow = slowRun.id();
            log.info("Experiment D: baseline={}ms under-latency={}ms ({}ms injected per round trip)",
                baseline.millis(), slowRun.millis(), LATENCY_MS * 2);
            assertThat(slowRun.millis())
                // Completion requires at least one full trip through the proxy
                // (publish up + delivery down = 2 x LATENCY_MS), so >= 900 ms
                // proves the delay was felt while allowing the confirm and
                // delivery legs to pipeline (observed 1271-3186 ms vs 221 ms
                // baseline).
                .as("injected round-trip delay must be felt by the job path")
                .isGreaterThanOrEqualTo(900);
            assertThat(attempts(slow)).isEqualTo(1);
            assertThat(findings(slow)).isEqualTo(9);
            assertThat(db.queryForObject(
                "SELECT count(*) FROM job_attempt WHERE job_id=?", Integer.class, slow))
                .isEqualTo(1);
            assertThat(db.queryForObject(
                "SELECT published_at IS NOT NULL FROM outbox_event WHERE job_id=?",
                Boolean.class, slow)).isTrue();

            // A second job while latency is still active: scheduled work keeps
            // cycling under slowness, not only after the fault is removed.
            UUID second = createJob();
            awaitCompleted(second);
            assertThat(attempts(second)).isEqualTo(1);
            assertThat(findings(second)).isEqualTo(9);
            await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(queueCount()).isZero());
        } finally {
            upstream.remove();
            downstream.remove();
        }

        // Recovery: latency removed, normal operation resumes immediately.
        assertThat(proxy.toxics().getAll()).isEmpty();
        UUID after = createJob();
        awaitCompleted(after);
        assertThat(attempts(after)).isEqualTo(1);
        assertThat(findings(after)).isEqualTo(9);
        assertThat(db.queryForObject(
            "SELECT count(*) FROM job_attempt WHERE job_id=?", Integer.class, after))
            .isEqualTo(1);
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(queueCount()).isZero());
    }

    private record Measured(UUID id, long millis) {}

    /**
     * Creates a job, waits for completion and returns its id plus the
     * wall-clock duration of create → COMPLETED → queue drained.
     */
    private Measured measuredJob() {
        long started = System.nanoTime();
        UUID id = createJob();
        awaitCompleted(id);
        long elapsed = (System.nanoTime() - started) / 1_000_000;
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(queueCount()).isZero());
        return new Measured(id, elapsed);
    }

    private UUID createJob() {
        var response = http.postForEntity("/api/v1/analyses", Map.of("path", "fixtures"), Map.class);
        assertThat(response.getStatusCode().value()).isEqualTo(202);
        return UUID.fromString((String) response.getBody().get("id"));
    }

    private void awaitCompleted(UUID id) {
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
            assertThat(status(id)).isEqualTo("COMPLETED"));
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

    private int queueCount() {
        var properties = rabbitAdmin.getQueueProperties(MessagingConfig.QUEUE);
        return properties == null ? 0 : (Integer) properties.get(RabbitAdmin.QUEUE_MESSAGE_COUNT);
    }
}
