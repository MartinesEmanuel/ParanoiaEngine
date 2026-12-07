package com.paranoia.distributed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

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
 * Toxiproxy Experiment B — RabbitMQ unavailable.
 *
 * Hypothesis: temporary broker unavailability must not silently lose jobs that
 * were already persisted through the transactional outbox.
 *
 * Validates: submission during the outage, persistence of the outbox event,
 * publisher failures with bounded backoff, broker recovery, later publication,
 * correct processing and absence of duplicated results.
 */
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles({"api", "worker"})
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RabbitToxiproxyIntegrationTest {
    private static final Path SOURCE_ROOT = Path.of(System.getProperty("user.dir"))
        .getParent().resolve("paranoia-engine/src/test/resources").toAbsolutePath().normalize();
    private static final Network NETWORK = Network.newNetwork();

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
        // Boot defaults channel RPC to 10 minutes; during a blackholed cut the
        // gauge collector would pin a scheduler thread for that long.
        registry.add("spring.rabbitmq.channel-rpc-timeout", () -> "5s");
        registry.add("paranoia.source-root", () -> SOURCE_ROOT.toString());
        registry.add("paranoia.recovery.poll-ms", () -> "1000");
        registry.add("paranoia.outbox.poll-ms", () -> "100");
    }

    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate db;
    @Autowired RabbitAdmin rabbitAdmin;

    @Test
    void brokerOutageDoesNotLosePersistedJobAndRecoversWithoutDuplicates() throws Exception {
        // Baseline: the proxied broker path works before the outage.
        UUID before = createJob();
        awaitCompleted(before);
        assertThat(findings(before)).isEqualTo(9);
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(queueCount()).isZero());

        // Cut every TCP connection through the proxy, in both directions.
        proxy.setConnectionCut(true);
        UUID jobId;
        try {
            jobId = createJob();

            // The job and its outbox event are persisted; the publisher keeps
            // retrying with bounded backoff and records the failure. Each failed
            // attempt during a full cut pays connect/handshake/confirm timeouts,
            // so reaching a second attempt legitimately takes tens of seconds.
            await().atMost(Duration.ofSeconds(90)).untilAsserted(() -> {
                assertThat(db.queryForObject(
                    "SELECT count(*) FROM outbox_event WHERE job_id=? AND published_at IS NULL",
                    Integer.class, jobId)).isEqualTo(1);
                assertThat(db.queryForObject(
                    "SELECT publish_attempts FROM outbox_event WHERE job_id=?",
                    Integer.class, jobId)).isGreaterThanOrEqualTo(2);
            });
            assertThat(db.queryForObject(
                "SELECT last_publish_error FROM outbox_event WHERE job_id=?", String.class, jobId))
                .isNotBlank();
            assertThat(status(jobId)).isEqualTo("QUEUED");
            assertThat(findings(jobId)).isZero();
            // Nothing reached the broker: exec runs inside the container and
            // bypasses the proxy, so this query stays valid during the outage.
            assertThat(brokerReadyMessages()).isZero();
        } finally {
            proxy.setConnectionCut(false);
        }

        // Recovery: the outbox publishes once the backoff window elapses and the
        // worker processes the job exactly once.
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
            assertThat(db.queryForObject(
                "SELECT published_at IS NOT NULL FROM outbox_event WHERE job_id=?",
                Boolean.class, jobId)).isTrue());
        awaitCompleted(jobId);
        assertThat(attempts(jobId)).isEqualTo(1);
        assertThat(findings(jobId)).isEqualTo(9);
        assertThat(db.queryForObject(
            "SELECT count(*) FROM job_attempt WHERE job_id=?", Integer.class, jobId)).isEqualTo(1);
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(queueCount()).isZero());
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

    private int brokerReadyMessages() throws Exception {
        var result = rabbit.execInContainer("rabbitmqctl", "list_queues", "-q", "name", "messages_ready");
        for (String line : result.getStdout().split("\n")) {
            String[] columns = line.trim().split("\t");
            if (columns.length >= 2 && columns[0].equals(MessagingConfig.QUEUE)) {
                return Integer.parseInt(columns[1].trim());
            }
        }
        return 0;
    }
}
