package com.paranoia.distributed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * Independent-worker validation — separately launched worker JVMs.
 *
 * The existing two-consumer test runs two listener consumers inside one test
 * JVM. This test launches real worker JVMs as child processes against shared
 * PostgreSQL and RabbitMQ containers and validates:
 *
 * 1. two independent processes consume the same queue and each completes work
 *    (per-process Prometheus counters), with exactly one attempt per job;
 * 2. SIGKILLing both workers mid-flight never loses a dispatched job: the
 *    broker requeues the unacked dispatch, a fresh worker fences the stale
 *    delivery with claim() == 0, and lease-expiry recovery re-executes the
 *    orphaned job exactly once (the 600 s production lease is simulated by
 *    backdating `lease_until`);
 * 3. final state is consistent: findings exactly 9 per job (no duplicates),
 *    job_attempt/analysis_run rows equal to the attempt count, DLQ empty.
 */
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("api")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class IndependentWorkerIntegrationTest {
    private static final String SOURCE_REL = "paranoia-engine/src/test/resources/fixtures";
    private static final Pattern TOMCAT_PORT = Pattern.compile("Tomcat started on port (\\d+)");
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final List<Process> WORKERS = new ArrayList<>();

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    static final RabbitMQContainer rabbit = new RabbitMQContainer(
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
        registry.add("paranoia.source-root", IndependentWorkerIntegrationTest::repoRoot);
        registry.add("paranoia.outbox.poll-ms", () -> "100");
        registry.add("paranoia.recovery.poll-ms", () -> "1000");
    }

    @TempDir
    Path logs;

    @Autowired JobStore store;
    @Autowired JdbcTemplate db;
    @Autowired RabbitAdmin rabbitAdmin;

    @AfterAll
    static void stopAllWorkers() {
        for (Process process : WORKERS) {
            if (process.isAlive()) process.destroyForcibly();
            try {
                process.waitFor(15, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Test
    void separateWorkerJvmsProcessJobsWithFencingAndLeaseRecovery() throws Exception {
        Worker workerA = startWorker("worker-a");
        Worker workerB = startWorker("worker-b");

        // Phase 1 — two independent JVMs share the queue.
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
            assertThat(consumers()).isEqualTo(2));
        List<UUID> shared = submit(6);
        awaitAllCompleted(shared);
        for (UUID id : shared) {
            assertThat(attempts(id)).isEqualTo(1);
            assertThat(findings(id)).isEqualTo(9);
            assertThat(jobAttempts(id)).isEqualTo(1);
            assertThat(analysisRuns(id)).isEqualTo(1);
        }
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
            assertThat(queueCount()).isZero());
        assertThat(promCounter(workerA.port(), "paranoia_jobs_completed_total"))
            .as("worker A JVM must have completed at least one job")
            .isGreaterThanOrEqualTo(1);
        assertThat(promCounter(workerB.port(), "paranoia_jobs_completed_total"))
            .as("worker B JVM must have completed at least one job")
            .isGreaterThanOrEqualTo(1);

        // Phase 2 — SIGKILL both workers while a job is in flight. The kill is
        // retried against fresh workers until a claim is provably caught
        // mid-processing (a RUNNING row observed at kill time).
        List<UUID> killJobs = new ArrayList<>();
        Set<UUID> orphans = Set.of();
        for (int round = 0; round < 4 && orphans.isEmpty(); round++) {
            List<UUID> roundJobs = submit(12);
            killJobs.addAll(roundJobs);
            await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(!runningIds().isEmpty() || allCompleted(roundJobs)).isTrue());
            kill(workerA);
            kill(workerB);
            orphans = new HashSet<>(runningIds());
            if (orphans.isEmpty()) {
                workerA = startWorker("worker-a-round" + round);
                workerB = startWorker("worker-b-round" + round);
                await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                    assertThat(consumers()).isEqualTo(2));
            }
        }
        assertThat(orphans)
            .as("a job must be caught in flight when both worker JVMs are SIGKILLed")
            .isNotEmpty();

        // Phase 3 — a fresh worker JVM picks up the requeued dispatch, fences
        // the stale delivery (claim returns 0), and after lease expiry the
        // recovery path re-executes the orphan exactly once.
        Worker workerC = startWorker("worker-c");
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
            assertThat(consumers()).isEqualTo(1));
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
            assertThat(queueCount()).isZero());
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
            assertThat(promCounter(workerC.port(), "paranoia_messages_duplicate_claims_total"))
                .isGreaterThanOrEqualTo(1));

        // Production lease is 600 s; backdating simulates its expiry instead
        // of sleeping. Only orphaned RUNNING rows exist at this point.
        db.update("UPDATE analysis_job SET lease_until = now() - interval '1 second' " +
            "WHERE status='RUNNING'");

        await().atMost(Duration.ofSeconds(120)).untilAsserted(() -> {
            for (UUID id : killJobs) assertThat(status(id)).isEqualTo("COMPLETED");
        });
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
            assertThat(queueCount()).isZero());
        for (UUID id : killJobs) {
            int attemptCount = attempts(id);
            assertThat(attemptCount)
                .as("job %s attempts", id)
                .isBetween(1, 2);
            assertThat(findings(id))
                .as("job %s must have exactly the deterministic findings (no duplicates)", id)
                .isEqualTo(9);
            assertThat(jobAttempts(id)).isEqualTo(attemptCount);
            assertThat(analysisRuns(id)).isEqualTo(attemptCount);
            assertThat(lastOutcome(id)).isEqualTo("COMPLETED");
        }
        for (UUID id : orphans) {
            assertThat(attempts(id))
                .as("orphan %s must be re-executed by lease recovery", id)
                .isEqualTo(2);
        }
        assertThat(promCounter(workerC.port(), "paranoia_jobs_completed_total"))
            .isGreaterThanOrEqualTo(orphans.size());
        assertThat(queueCount(MessagingConfig.DLQ)).isZero();
    }

    private record Worker(Process process, Path log, int port) {}

    private Worker startWorker(String name) throws Exception {
        Path log = logs.resolve(name + ".log");
        String classpath = System.getProperty("surefire.test.class.path");
        if (classpath == null || classpath.isBlank()) classpath = System.getProperty("java.class.path");
        Path workingDir = Path.of(System.getProperty("user.dir"));
        classpath = Arrays.stream(classpath.split(File.pathSeparator))
            .map(entry -> {
                Path path = Path.of(entry);
                return path.isAbsolute() ? entry : workingDir.resolve(entry).toString();
            })
            .collect(Collectors.joining(File.pathSeparator));
        List<String> command = List.of(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-cp", classpath,
            "com.paranoia.distributed.DistributedApplication",
            "--spring.profiles.active=worker",
            "--server.port=0",
            "--spring.datasource.url=" + postgres.getJdbcUrl(),
            "--spring.datasource.username=" + postgres.getUsername(),
            "--spring.datasource.password=" + postgres.getPassword(),
            "--spring.rabbitmq.host=" + rabbit.getHost(),
            "--spring.rabbitmq.port=" + rabbit.getAmqpPort(),
            "--spring.rabbitmq.username=" + rabbit.getAdminUsername(),
            "--spring.rabbitmq.password=" + rabbit.getAdminPassword(),
            "--paranoia.source-root=" + repoRoot(),
            "--paranoia.outbox.poll-ms=100",
            "--paranoia.recovery.poll-ms=1000",
            // No Redis container in this test; the Redis health indicator
            // would otherwise keep /actuator/health at 503.
            "--management.health.redis.enabled=false");
        Process process = new ProcessBuilder(command)
            .redirectErrorStream(true)
            .redirectOutput(log.toFile())
            .start();
        WORKERS.add(process);

        int port = -1;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
        while (System.nanoTime() < deadline && port < 0) {
            if (!process.isAlive()) {
                throw new IllegalStateException("worker " + name + " exited with code "
                    + process.exitValue() + "\n" + tail(log));
            }
            Matcher matcher = TOMCAT_PORT.matcher(Files.readString(log));
            if (matcher.find()) port = Integer.parseInt(matcher.group(1));
            else Thread.sleep(250);
        }
        if (port < 0) {
            throw new IllegalStateException("worker " + name + " never reported a port\n" + tail(log));
        }
        int healthPort = port;
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
            assertThat(httpStatus("http://127.0.0.1:" + healthPort + "/actuator/health"))
                .as("worker health endpoint")
                .isEqualTo(200));
        return new Worker(process, log, port);
    }

    private void kill(Worker worker) throws InterruptedException {
        worker.process().destroyForcibly();
        assertThat(worker.process().waitFor(30, TimeUnit.SECONDS))
            .as("worker JVM must exit after SIGKILL")
            .isTrue();
    }

    private List<UUID> submit(int count) {
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < count; i++) ids.add(store.create(SOURCE_REL));
        return ids;
    }

    private void awaitAllCompleted(List<UUID> ids) {
        await().atMost(Duration.ofSeconds(90)).untilAsserted(() -> {
            for (UUID id : ids) assertThat(status(id)).isEqualTo("COMPLETED");
        });
    }

    private boolean allCompleted(List<UUID> ids) {
        for (UUID id : ids) {
            if (!"COMPLETED".equals(status(id))) return false;
        }
        return true;
    }

    private List<UUID> runningIds() {
        return db.queryForList("SELECT id FROM analysis_job WHERE status='RUNNING'", UUID.class);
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

    private int jobAttempts(UUID id) {
        return db.queryForObject("SELECT count(*) FROM job_attempt WHERE job_id=?", Integer.class, id);
    }

    private int analysisRuns(UUID id) {
        return db.queryForObject("SELECT count(*) FROM analysis_run WHERE job_id=?", Integer.class, id);
    }

    private String lastOutcome(UUID id) {
        return db.queryForObject("SELECT outcome FROM job_attempt WHERE job_id=? " +
            "ORDER BY attempt DESC LIMIT 1", String.class, id);
    }

    private int queueCount() {
        return queueCount(MessagingConfig.QUEUE);
    }

    private int queueCount(String queue) {
        var properties = rabbitAdmin.getQueueProperties(queue);
        return properties == null ? 0 : (Integer) properties.get(RabbitAdmin.QUEUE_MESSAGE_COUNT);
    }

    private int consumers() {
        var properties = rabbitAdmin.getQueueProperties(MessagingConfig.QUEUE);
        return properties == null ? 0 : (Integer) properties.get(RabbitAdmin.QUEUE_CONSUMER_COUNT);
    }

    private static String repoRoot() {
        return Path.of(System.getProperty("user.dir")).getParent().toString();
    }

    private static int httpStatus(String url) {
        try {
            return HTTP.send(HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString()).statusCode();
        } catch (Exception unreachable) {
            return -1;
        }
    }

    private static double promCounter(int port, String metric) throws Exception {
        String body = HTTP.send(HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/actuator/prometheus")).GET().build(),
            HttpResponse.BodyHandlers.ofString()).body();
        Matcher matcher = Pattern.compile("^" + Pattern.quote(metric) +
            "(?:\\{[^}]*\\})?\\s+([0-9.eE+]+)", Pattern.MULTILINE).matcher(body);
        return matcher.find() ? Double.parseDouble(matcher.group(1)) : 0.0;
    }

    private static String tail(Path log) {
        try {
            String text = Files.readString(log);
            return text.length() > 3000 ? text.substring(text.length() - 3000) : text;
        } catch (Exception unreadable) {
            return "<log unreadable>";
        }
    }
}
