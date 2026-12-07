package com.paranoia.distributed;

import static org.assertj.core.api.Assertions.assertThat;

import com.paranoia.engine.model.FragilidadePoint;
import com.paranoia.engine.model.FragilidadeType;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class JobStoreIntegrationTest {
    @Container static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }
    @Autowired JobStore store;
    @Autowired JdbcTemplate db;

    @Test
    void expiredLeaseSchedulesRetryAndFencesTheOldWorker() {
        UUID id = store.create("fixtures");
        int oldAttempt = store.claim(id);
        assertThat(oldAttempt).isEqualTo(1);
        db.update("UPDATE analysis_job SET lease_until=now() - interval '1 second' WHERE id=?", id);

        store.recoverStale();
        assertThat(store.get(id).get("status")).isEqualTo("RETRY_PENDING");
        assertThat(db.queryForObject("SELECT count(*) FROM outbox_event WHERE job_id=?", Integer.class, id)).isEqualTo(2);

        var staleFinding = new FragilidadePoint(FragilidadeType.TRANSACAO, "OldWorker", "run", 1, "", "stale");
        store.complete(id, oldAttempt, List.of(staleFinding));
        assertThat(store.get(id).get("status")).isEqualTo("RETRY_PENDING");
        assertThat(store.findings(id, 10, 0)).isEmpty();
    }

    @Test
    void staleQueuedDispatchesAreRetriedOnlyWithinPersistentLimit() {
        UUID id = store.create("fixtures");
        for (int recovery = 0; recovery < JobStore.MAX_ATTEMPTS + 1; recovery++) {
            db.update("UPDATE outbox_event SET published_at=now() WHERE job_id=?", id);
            db.update("UPDATE analysis_job SET updated_at=now() - interval '1 hour' WHERE id=?", id);
            store.recoverStale();
        }
        assertThat(store.get(id).get("status")).isEqualTo("FAILED");
        assertThat(db.queryForObject("SELECT dispatch_recoveries FROM analysis_job WHERE id=?", Integer.class, id))
            .isEqualTo(JobStore.MAX_ATTEMPTS);
        assertThat(db.queryForObject("SELECT count(*) FROM job_attempt WHERE job_id=? AND outcome='FAILED'", Integer.class, id))
            .isEqualTo(1);
    }

    @Test
    void retryPendingDispatchIsClaimableBeforeThePublisherFlipsTheStatus() {
        UUID id = store.create("fixtures");
        assertThat(store.claim(id)).isEqualTo(1);
        assertThat(store.fail(id, 1, "simulated transient failure", true)).isTrue();
        assertThat(store.get(id).get("status")).isEqualTo("RETRY_PENDING");

        // OutboxPublisher sends the retry message before its transaction commits
        // the RETRY_PENDING -> QUEUED flip, so the worker can claim while the job
        // still reads RETRY_PENDING. Returning 0 here made the worker ACK and drop
        // the only retry dispatch (observed as a stalled job in the broker suite).
        assertThat(store.claim(id)).isEqualTo(2);
        assertThat(store.get(id).get("status")).isEqualTo("RUNNING");
        assertThat(db.queryForObject("SELECT attempts FROM analysis_job WHERE id=?", Integer.class, id))
            .isEqualTo(2);
        assertThat(db.queryForObject("SELECT count(*) FROM job_attempt WHERE job_id=?", Integer.class, id))
            .isEqualTo(1);
    }

    @Test
    void migrationOutboxAndDuplicateClaim() {
        UUID id = store.create("fixtures");
        assertThat(db.queryForObject("SELECT count(*) FROM flyway_schema_history", Integer.class)).isPositive();
        assertThat(db.queryForObject("SELECT count(*) FROM outbox_event WHERE job_id=?", Integer.class, id)).isEqualTo(1);
        int attempt = store.claim(id);
        assertThat(attempt).isEqualTo(1);
        assertThat(store.claim(id)).isZero();
        var finding = new FragilidadePoint(FragilidadeType.TRANSACAO, "Example", "run", 1, "", "Potential risk");
        store.complete(id, attempt, List.of(finding));
        assertThat(store.claim(id)).isZero(); // Redelivery after commit must not reclaim a completed job.
        store.complete(id, attempt, List.of(finding));
        assertThat(store.get(id).get("status")).isEqualTo("COMPLETED");
        assertThat(store.findings(id, 10, 0)).hasSize(1);
        assertThat(db.queryForObject("SELECT count(*) FROM job_attempt WHERE job_id=?", Integer.class, id)).isEqualTo(1);
    }
}
