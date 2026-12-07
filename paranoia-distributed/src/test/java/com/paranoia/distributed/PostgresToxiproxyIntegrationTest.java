package com.paranoia.distributed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.listener.MessageListenerContainer;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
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
 * Toxiproxy Experiment C — PostgreSQL unavailable.
 *
 * Hypothesis: temporary database unavailability must not cause a premature ACK,
 * a partial claim or a lost job. The worker has to fail within a bounded time,
 * requeue the delivery and process the job exactly once after recovery.
 *
 * Validates: persistence before the outage, bounded JDBC failure with requeue
 * (no ACK, no claim, no findings while cut), retention of the message in the
 * broker, and exactly-once completion after the database returns.
 */
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles({"api", "worker"})
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PostgresToxiproxyIntegrationTest {
    private static final Path SOURCE_ROOT = Path.of(System.getProperty("user.dir"))
        .getParent().resolve("paranoia-engine/src/test/resources").toAbsolutePath().normalize();
    private static final Network NETWORK = Network.newNetwork();
    // pgjdbc defaults socketTimeout to 0 (wait forever): without a bound a
    // blackholed database pins the listener thread instead of failing fast.
    private static final int SOCKET_TIMEOUT_SECONDS = 10;

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
        .withNetwork(NETWORK).withNetworkAliases("postgres-db");

    @Container
    static final RabbitMQContainer rabbit = new RabbitMQContainer(
        DockerImageName.parse("rabbitmq:3.13-alpine").asCompatibleSubstituteFor("rabbitmq"));

    @Container
    static final ToxiproxyContainer toxiproxy = new ToxiproxyContainer(
        DockerImageName.parse("ghcr.io/shopify/toxiproxy:2.5.0")).withNetwork(NETWORK);

    static ToxiproxyContainer.ContainerProxy proxy;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        proxy = toxiproxy.getProxy("postgres-db", 5432);
        // The application reaches PostgreSQL only through the proxy; the test
        // keeps a direct connection to observe the database during the cut.
        registry.add("spring.datasource.url", () -> "jdbc:postgresql://" + toxiproxy.getHost() + ":"
            + proxy.getProxyPort() + "/" + postgres.getDatabaseName()
            + "?socketTimeout=" + SOCKET_TIMEOUT_SECONDS);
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
    @Autowired RabbitAdmin rabbitAdmin;
    @Autowired RabbitListenerEndpointRegistry listeners;
    @Autowired PlatformMetrics metrics;

    private JdbcTemplate direct;

    @Test
    void databaseOutageRequeuesWithoutAckAndCompletesExactlyOnceAfterRecovery() throws Exception {
        // Direct connection bypassing the proxy: the application's datasource is
        // cut off from PostgreSQL during the experiment, this one must not be.
        direct = new JdbcTemplate(new DriverManagerDataSource(
            postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));

        // Baseline: the proxied path works and the job completes normally.
        UUID baseline = createJob();
        awaitCompleted(baseline);
        assertThat(findings(baseline)).isEqualTo(9);
        await().pollInterval(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(15))
            .untilAsserted(() -> assertThat(brokerMessages()).isZero());

        // Freeze consumption so the next delivery is forced to happen during the
        // outage. The queue is fully drained first, so nothing is in flight when
        // the container stops and nothing is requeued behind the new job.
        var containers = listeners.getListenerContainers();
        assertThat(containers).hasSize(1);
        MessageListenerContainer listener = containers.iterator().next();
        listener.stop();
        await().pollInterval(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(15))
            .untilAsserted(() -> assertThat(consumers()).isZero());

        // Persist the job and publish its outbox event while the database is healthy.
        UUID jobId = createJob();
        await().pollInterval(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(direct.queryForObject(
                "SELECT published_at IS NOT NULL FROM outbox_event WHERE job_id=?",
                Boolean.class, jobId)).isTrue();
            assertThat(queueCount(MessagingConfig.QUEUE)).isEqualTo(1);
        });
        assertThat(status(jobId)).isEqualTo("QUEUED");
        assertThat(attempts(jobId)).isZero();

        // Blackhole every packet between the application and PostgreSQL.
        double redeliveriesBefore = redeliveries();
        proxy.setConnectionCut(true);
        listener.start();
        try {
            await().pollInterval(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(consumers()).isEqualTo(1));
            // The delivery must fail within the JDBC socket timeout and be
            // nacked back to the queue instead of acknowledged.
            await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(redeliveries()).isGreaterThan(redeliveriesBefore));

            // While the database is unreachable nothing may advance: no claim,
            // no findings, no attempt rows — and the message still exists. Every
            // ACK path in the worker needs the database, so a missing message
            // here would prove a premature acknowledge.
            assertThat(status(jobId)).isEqualTo("QUEUED");
            assertThat(attempts(jobId)).isZero();
            assertThat(findings(jobId)).isZero();
            assertThat(direct.queryForObject(
                "SELECT count(*) FROM job_attempt WHERE job_id=?", Integer.class, jobId)).isZero();
            assertThat(direct.queryForObject(
                "SELECT count(*) FROM analysis_run WHERE job_id=?", Integer.class, jobId)).isZero();
            assertThat(brokerMessages()).isEqualTo(1);
            assertThat(queueCount(MessagingConfig.DLQ)).isZero();
        } finally {
            proxy.setConnectionCut(false);
        }

        // Recovery: the requeued delivery is claimed and completed exactly once.
        awaitCompleted(jobId);
        assertThat(attempts(jobId)).isEqualTo(1);
        assertThat(findings(jobId)).isEqualTo(9);
        assertThat(direct.queryForObject(
            "SELECT count(*) FROM job_attempt WHERE job_id=?", Integer.class, jobId)).isEqualTo(1);
        assertThat(direct.queryForObject(
            "SELECT count(*) FROM analysis_run WHERE job_id=?", Integer.class, jobId)).isEqualTo(1);
        // The message survived through requeue, not through the slow 600s
        // dispatch-recovery path.
        assertThat(direct.queryForObject(
            "SELECT dispatch_recoveries FROM analysis_job WHERE id=?", Integer.class, jobId)).isZero();
        await().pollInterval(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(15))
            .untilAsserted(() -> assertThat(brokerMessages()).isZero());
        assertThat(queueCount(MessagingConfig.DLQ)).isZero();
    }

    private UUID createJob() {
        var response = http.postForEntity("/api/v1/analyses", Map.of("path", "fixtures"), Map.class);
        assertThat(response.getStatusCode().value()).isEqualTo(202);
        return UUID.fromString((String) response.getBody().get("id"));
    }

    private void awaitCompleted(UUID id) {
        await().pollInterval(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(60)).untilAsserted(() ->
            assertThat(status(id)).isEqualTo("COMPLETED"));
    }

    private String status(UUID id) {
        return direct.queryForObject("SELECT status FROM analysis_job WHERE id=?", String.class, id);
    }

    private int attempts(UUID id) {
        return direct.queryForObject("SELECT attempts FROM analysis_job WHERE id=?", Integer.class, id);
    }

    private int findings(UUID id) {
        return direct.queryForObject("SELECT count(*) FROM finding WHERE job_id=?", Integer.class, id);
    }

    private double redeliveries() {
        return metrics.registry().counter("paranoia.messages.redeliveries").count();
    }

    private int queueCount(String queue) {
        var properties = rabbitAdmin.getQueueProperties(queue);
        return properties == null ? 0 : (Integer) properties.get(RabbitAdmin.QUEUE_MESSAGE_COUNT);
    }

    private int consumers() {
        var properties = rabbitAdmin.getQueueProperties(MessagingConfig.QUEUE);
        return properties == null ? 0 : (Integer) properties.get(RabbitAdmin.QUEUE_CONSUMER_COUNT);
    }

    /** Ready plus unacknowledged messages: the delivery must never vanish. */
    private int brokerMessages() throws Exception {
        var result = rabbit.execInContainer("rabbitmqctl", "list_queues", "-q", "name",
            "messages_ready", "messages_unacknowledged");
        for (String line : result.getStdout().split("\n")) {
            String[] columns = line.trim().split("\t");
            if (columns.length >= 3 && columns[0].equals(MessagingConfig.QUEUE)) {
                return Integer.parseInt(columns[1].trim()) + Integer.parseInt(columns[2].trim());
            }
        }
        return 0;
    }
}
