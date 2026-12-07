package com.paranoia.distributed;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paranoia.engine.model.FragilidadePoint;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JobStore {
    static final int MAX_ATTEMPTS = 3;
    private static final long LEASE_SECONDS = 600;
    private static final int QUEUED_RECOVERY_SECONDS = 600;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final PlatformMetrics metrics;

    JobStore(JdbcTemplate db, ObjectMapper json, PlatformMetrics metrics) {
        this.db = db;
        this.json = json;
        this.metrics = metrics;
    }

    @Transactional
    public UUID create(String sourcePath) {
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO analysis_job(id,source_path,status) VALUES (?,?, 'CREATED')", id, sourcePath);
        enqueue(id, 0);
        db.update("UPDATE analysis_job SET status='QUEUED', updated_at=now() WHERE id=?", id);
        metrics.jobCreated();
        return id;
    }

    private void enqueue(UUID id, long delaySeconds) {
        String payload;
        try { payload = json.writeValueAsString(Map.of("version", 2, "jobId", id.toString())); }
        catch (JsonProcessingException e) { throw new IllegalStateException(e); }
        db.update("INSERT INTO outbox_event(id,job_id,event_type,payload,available_at) " +
                "VALUES (?,?,'AnalysisRequested',?,now() + (? * interval '1 second'))",
            UUID.randomUUID(), id, payload, delaySeconds);
    }

    public Map<String, Object> get(UUID id) {
        List<Map<String, Object>> rows = db.queryForList(
            "SELECT id,source_path,status,attempts,created_at,updated_at,error_message FROM analysis_job WHERE id=?", id);
        if (rows.isEmpty()) throw new JobNotFoundException();
        return rows.getFirst();
    }

    public boolean exists(UUID id) {
        Integer count = db.queryForObject("SELECT count(*) FROM analysis_job WHERE id=?", Integer.class, id);
        return count != null && count > 0;
    }

    public List<Map<String, Object>> findings(UUID id, int limit, int offset) {
        get(id);
        return db.queryForList("SELECT ordinal,type,class_name,method_name,line_number,evidence,description FROM finding WHERE job_id=? ORDER BY ordinal LIMIT ? OFFSET ?", id, limit, offset);
    }

    @Transactional
    public int claim(UUID id) {
        // RETRY_PENDING is claimable: OutboxPublisher sends the retry dispatch
        // before its transaction commits the RETRY_PENDING -> QUEUED flip, so a
        // message can arrive while the job still reads RETRY_PENDING. Requiring
        // QUEUED alone made claim() return 0 there and the worker ACKed the only
        // retry dispatch, leaving the job QUEUED until the 600 s dispatch recovery.
        int changed = db.update("UPDATE analysis_job SET status='RUNNING',attempts=attempts+1," +
            "lease_until=now() + (? * interval '1 second'),updated_at=now() " +
            "WHERE id=? AND status IN ('QUEUED','RETRY_PENDING') AND attempts<?", LEASE_SECONDS, id, MAX_ATTEMPTS);
        if (changed == 0) {
            metrics.duplicateClaim();
            return 0;
        }
        int attempt = db.queryForObject("SELECT attempts FROM analysis_job WHERE id=?", Integer.class, id);
        Double waitSeconds = db.queryForObject("SELECT extract(epoch from now()-created_at) FROM analysis_job WHERE id=?",
            Double.class, id);
        if (waitSeconds != null) metrics.queueWait(java.time.Duration.ofNanos((long) (waitSeconds * 1_000_000_000)));
        db.update("INSERT INTO analysis_run(job_id,attempt) VALUES (?,?)", id, attempt);
        return attempt;
    }

    @Transactional
    public void complete(UUID id, int attempt, List<FragilidadePoint> findings) {
        if (db.update("UPDATE analysis_job SET status='COMPLETED',lease_until=NULL,updated_at=now() " +
                "WHERE id=? AND status='RUNNING' AND attempts=? AND lease_until>now()", id, attempt) != 1) return;
        for (int i = 0; i < findings.size(); i++) {
            FragilidadePoint f = findings.get(i);
            db.update("INSERT INTO finding(job_id,ordinal,type,class_name,method_name,line_number,evidence,description) VALUES (?,?,?,?,?,?,?,?)",
                id, i, f.tipo().name(), f.classeOrigem(), f.metodoOrigem(), f.linha(), f.trechoCodigo(), f.descricaoTecnica());
        }
        db.update("UPDATE analysis_run SET finished_at=now() WHERE job_id=? AND attempt=?", id, attempt);
        db.update("INSERT INTO job_attempt(job_id,attempt,outcome) VALUES (?,?,'COMPLETED')", id, attempt);
        metrics.jobCompleted();
    }

    /** Returns true when another persistent attempt was scheduled. */
    @Transactional
    public boolean fail(UUID id, int attempt, String reason, boolean retryable) {
        String safeReason = truncate(reason);
        boolean retry = retryable && attempt < MAX_ATTEMPTS;
        String next = retry ? "RETRY_PENDING" : "FAILED";
        if (db.update("UPDATE analysis_job SET status=?,error_message=?,lease_until=NULL,updated_at=now() " +
                "WHERE id=? AND status='RUNNING' AND attempts=?", next, safeReason, id, attempt) != 1) return false;
        db.update("UPDATE analysis_run SET finished_at=now() WHERE job_id=? AND attempt=?", id, attempt);
        db.update("INSERT INTO job_attempt(job_id,attempt,outcome,error_message) VALUES (?,?,?,?)",
            id, attempt, next, safeReason);
        if (retry) {
            enqueue(id, backoffSeconds(attempt));
            metrics.retryScheduled();
        } else {
            metrics.jobFailed();
        }
        return retry;
    }

    @Transactional
    public boolean cancel(UUID id) {
        List<Map<String, Object>> rows = db.queryForList(
            "SELECT status,attempts FROM analysis_job WHERE id=? FOR UPDATE", id);
        if (rows.isEmpty()) throw new JobNotFoundException();
        String status = (String) rows.getFirst().get("status");
        int attempt = ((Number) rows.getFirst().get("attempts")).intValue();
        if (List.of("COMPLETED", "FAILED", "CANCELLED").contains(status)) return false;
        if (db.update("UPDATE analysis_job SET status='CANCELLED',lease_until=NULL,updated_at=now() " +
                "WHERE id=? AND status=?", id, status) != 1) return false;
        if (status.equals("RUNNING")) {
            db.update("UPDATE analysis_run SET finished_at=now() WHERE job_id=? AND attempt=?", id, attempt);
            db.update("INSERT INTO job_attempt(job_id,attempt,outcome,error_message) VALUES (?,?,'CANCELLED','Cancelled by request') " +
                "ON CONFLICT (job_id,attempt) DO NOTHING", id, attempt);
        }
        metrics.jobCancelled();
        return true;
    }

    @Transactional
    public void recoverStale() {
        List<Map<String, Object>> stale = db.queryForList(
            "SELECT id,attempts FROM analysis_job WHERE status='RUNNING' AND lease_until < now() FOR UPDATE SKIP LOCKED");
        for (Map<String, Object> row : stale) {
            UUID id = (UUID) row.get("id");
            int attempt = ((Number) row.get("attempts")).intValue();
            boolean retry = attempt < MAX_ATTEMPTS;
            String state = retry ? "RETRY_PENDING" : "FAILED";
            String reason = "Worker lease expired";
            db.update("UPDATE analysis_run SET finished_at=now() WHERE job_id=? AND attempt=?", id, attempt);
            db.update("INSERT INTO job_attempt(job_id,attempt,outcome,error_message) VALUES (?,?,?,?) ON CONFLICT DO NOTHING",
                id, attempt, state, reason);
            int changed = db.update("UPDATE analysis_job SET status=?,error_message=?,lease_until=NULL,updated_at=now() WHERE id=? AND status='RUNNING' AND attempts=?",
                state, reason, id, attempt);
            if (changed != 1) continue;
            metrics.jobRecovered();
            if (retry) {
                enqueue(id, backoffSeconds(attempt));
                metrics.retryScheduled();
            } else {
                metrics.jobFailed();
            }
        }

        List<Map<String, Object>> unclaimed = db.queryForList(
            "SELECT id,attempts,dispatch_recoveries FROM analysis_job j " +
            "WHERE status='QUEUED' AND updated_at < now() - (? * interval '1 second') " +
            "AND NOT EXISTS (SELECT 1 FROM outbox_event e WHERE e.job_id=j.id AND e.published_at IS NULL) " +
            "FOR UPDATE SKIP LOCKED", QUEUED_RECOVERY_SECONDS);
        for (Map<String, Object> row : unclaimed) {
            UUID id = (UUID) row.get("id");
            int attempts = ((Number) row.get("attempts")).intValue();
            int dispatchRecoveries = ((Number) row.get("dispatch_recoveries")).intValue();
            if (dispatchRecoveries >= MAX_ATTEMPTS) {
                int changed = db.update("UPDATE analysis_job SET status='FAILED',error_message=?,updated_at=now() " +
                    "WHERE id=? AND status='QUEUED' AND dispatch_recoveries>=?",
                    "Message was not claimed after dispatch recovery limit", id, MAX_ATTEMPTS);
                if (changed == 1) {
                    db.update("INSERT INTO job_attempt(job_id,attempt,outcome,error_message) " +
                        "VALUES (?,?,'FAILED','Message was not claimed after dispatch recovery limit') ON CONFLICT DO NOTHING", id, attempts);
                    metrics.jobFailed();
                }
            } else if (db.update("UPDATE analysis_job SET dispatch_recoveries=dispatch_recoveries+1,updated_at=now() " +
                    "WHERE id=? AND status='QUEUED' AND dispatch_recoveries=?", id, dispatchRecoveries) == 1) {
                enqueue(id, backoffSeconds(dispatchRecoveries + 1));
                metrics.jobRecovered();
            }
        }
    }

    static long backoffSeconds(int attempt) {
        return Math.min(60L, 1L << Math.max(0, attempt - 1));
    }

    private static String truncate(String text) {
        String value = text == null ? "Unspecified analysis failure" : text;
        return value.substring(0, Math.min(value.length(), 500));
    }

    static class JobNotFoundException extends RuntimeException {}
}
