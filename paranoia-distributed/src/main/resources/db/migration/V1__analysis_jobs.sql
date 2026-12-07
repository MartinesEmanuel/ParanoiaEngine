CREATE TABLE analysis_job (
  id UUID PRIMARY KEY,
  source_path VARCHAR(512) NOT NULL,
  status VARCHAR(24) NOT NULL CHECK (status IN ('CREATED','QUEUED','RUNNING','COMPLETED','FAILED','RETRY_PENDING','CANCELLED')),
  attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 3),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  error_message VARCHAR(512)
);
CREATE INDEX analysis_job_status_updated_idx ON analysis_job(status, updated_at);
CREATE TABLE analysis_run (
  id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  job_id UUID NOT NULL REFERENCES analysis_job(id),
  attempt INTEGER NOT NULL,
  started_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  finished_at TIMESTAMPTZ,
  UNIQUE(job_id, attempt)
);
CREATE TABLE finding (
  id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  job_id UUID NOT NULL REFERENCES analysis_job(id),
  ordinal INTEGER NOT NULL,
  type VARCHAR(64) NOT NULL,
  class_name VARCHAR(512) NOT NULL,
  method_name VARCHAR(256),
  line_number INTEGER NOT NULL,
  evidence TEXT NOT NULL,
  description TEXT NOT NULL,
  UNIQUE(job_id, ordinal)
);
CREATE INDEX finding_job_idx ON finding(job_id, ordinal);
CREATE TABLE job_attempt (
  job_id UUID NOT NULL REFERENCES analysis_job(id),
  attempt INTEGER NOT NULL,
  outcome VARCHAR(24) NOT NULL,
  error_message VARCHAR(512),
  recorded_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY(job_id, attempt)
);
CREATE TABLE outbox_event (
  id UUID PRIMARY KEY,
  job_id UUID NOT NULL REFERENCES analysis_job(id),
  event_type VARCHAR(64) NOT NULL,
  payload TEXT NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  published_at TIMESTAMPTZ
);
CREATE INDEX outbox_pending_idx ON outbox_event(created_at) WHERE published_at IS NULL;
