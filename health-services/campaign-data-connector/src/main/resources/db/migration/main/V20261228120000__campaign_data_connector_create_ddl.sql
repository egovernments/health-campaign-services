-- One row per run. profile_id = name of the config folder. target = type and address it was sent to. buckets = the cycles or periods asked for, comma separated; empty = all.
CREATE TABLE IF NOT EXISTS eg_campaign_sync_run (
    id                  VARCHAR(64)  NOT NULL PRIMARY KEY,
    tenant_id           VARCHAR(256) NOT NULL,
    profile_id          VARCHAR(128) NOT NULL,
    campaign_number     VARCHAR(128) NOT NULL,
    target              VARCHAR(512) NOT NULL,
    mode                VARCHAR(16)  NOT NULL,
    status              VARCHAR(32)  NOT NULL,
    buckets             TEXT         NOT NULL DEFAULT '',
    summary             JSONB,
    error               TEXT,
    created_by          VARCHAR(128),
    created_time        BIGINT       NOT NULL,
    last_modified_time  BIGINT       NOT NULL
);

-- The lock: a profile can have only one run going on.
CREATE UNIQUE INDEX IF NOT EXISTS uk_eg_campaign_sync_run_running
    ON eg_campaign_sync_run (tenant_id, profile_id) WHERE status = 'RUNNING';
CREATE INDEX IF NOT EXISTS idx_eg_campaign_sync_run_profile
    ON eg_campaign_sync_run (tenant_id, profile_id, created_time);

-- What is sent in one request, and the target system's answer to it.
CREATE TABLE IF NOT EXISTS eg_campaign_sync_run_chunk (
    run_id              VARCHAR(64)  NOT NULL REFERENCES eg_campaign_sync_run (id),
    chunk_no            INTEGER      NOT NULL,
    status              VARCHAR(32)  NOT NULL,
    response            JSONB,
    last_modified_time  BIGINT       NOT NULL,
    PRIMARY KEY (run_id, chunk_no)
);

-- Every value, with the indicator, boundary and bucket it came from. place = where the target keeps it. payload = the way the target gets it.
CREATE TABLE IF NOT EXISTS eg_campaign_sync_run_value (
    run_id                  VARCHAR(64)  NOT NULL REFERENCES eg_campaign_sync_run (id),
    seq                     INTEGER      NOT NULL,
    chunk_no                INTEGER      NOT NULL,
    indicator               VARCHAR(256) NOT NULL,
    boundary                VARCHAR(256) NOT NULL,
    bucket                  VARCHAR(16)  NOT NULL,
    value                   NUMERIC      NOT NULL,
    place                   TEXT         NOT NULL,
    payload                 JSONB        NOT NULL,
    PRIMARY KEY (run_id, seq)
);
-- To find another campaign that wrote to the same place.
CREATE INDEX IF NOT EXISTS idx_eg_campaign_sync_run_value_place ON eg_campaign_sync_run_value (place);

-- What was not sent, or looks wrong.
CREATE TABLE IF NOT EXISTS eg_campaign_sync_run_issue (
    run_id      VARCHAR(64) NOT NULL REFERENCES eg_campaign_sync_run (id),
    seq         INTEGER     NOT NULL,
    severity    VARCHAR(8)  NOT NULL,
    reason      VARCHAR(128) NOT NULL,
    indicator   VARCHAR(256),
    boundary    VARCHAR(256),
    bucket      VARCHAR(16),
    detail      TEXT,
    PRIMARY KEY (run_id, seq)
);

-- Campaigns switched off, by hand or by an undo. Every other enabled one is sent.
CREATE TABLE IF NOT EXISTS eg_campaign_sync_paused (
    tenant_id        VARCHAR(256) NOT NULL,
    profile_id       VARCHAR(128) NOT NULL,
    paused_by        VARCHAR(128) NOT NULL,
    paused_time      BIGINT       NOT NULL,
    PRIMARY KEY (tenant_id, profile_id)
);
