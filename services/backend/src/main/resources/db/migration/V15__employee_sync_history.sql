CREATE TABLE employee_sync_state (
    source_id varchar(100) PRIMARY KEY,
    remote_modified timestamptz NOT NULL,
    content_sha256 varchar(64) NOT NULL,
    filename text NOT NULL,
    synced_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE employee_sync_run (
    id uuid PRIMARY KEY,
    source_id varchar(100) NOT NULL,
    started_at timestamptz NOT NULL DEFAULT now(),
    finished_at timestamptz,
    status varchar(20) NOT NULL CHECK (status IN ('RUNNING', 'SUCCESS', 'FAILED')),
    created_count integer,
    updated_count integer,
    unchanged_count integer,
    error_code varchar(50)
);
CREATE INDEX idx_employee_sync_run_started ON employee_sync_run(started_at DESC);
