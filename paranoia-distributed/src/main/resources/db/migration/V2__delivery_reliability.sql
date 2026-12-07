ALTER TABLE analysis_job
    ADD COLUMN lease_until TIMESTAMPTZ,
    ADD COLUMN dispatch_recoveries INTEGER NOT NULL DEFAULT 0 CHECK (dispatch_recoveries BETWEEN 0 AND 3);

ALTER TABLE outbox_event
    ADD COLUMN available_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    ADD COLUMN publish_attempts INTEGER NOT NULL DEFAULT 0 CHECK (publish_attempts >= 0),
    ADD COLUMN last_publish_error VARCHAR(512);

CREATE INDEX outbox_available_idx
    ON outbox_event(available_at, created_at)
    WHERE published_at IS NULL;

CREATE INDEX analysis_job_lease_idx
    ON analysis_job(lease_until)
    WHERE status = 'RUNNING';
