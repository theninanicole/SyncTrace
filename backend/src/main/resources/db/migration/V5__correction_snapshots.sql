-- T2 v2: the matrix frozen by "Finish correction". The newest row per team is its v2; earlier
-- rows are history. Hibernate (ddl-auto=update) creates this table on start; this file records it
-- (safe to re-run on the shared database).
CREATE TABLE IF NOT EXISTS validation_correction_snapshots (
    id                  BIGSERIAL PRIMARY KEY,
    team_id             VARCHAR(120) NOT NULL,
    triggered_by        VARCHAR(64),
    goals               INTEGER      NOT NULL,
    active_stages       INTEGER      NOT NULL,
    covered_cells       INTEGER      NOT NULL,
    total_cells         INTEGER      NOT NULL,
    fully_covered_goals INTEGER      NOT NULL,
    partial_goals       INTEGER      NOT NULL,
    unmapped_goals      INTEGER      NOT NULL,
    stage_coverage      VARCHAR(200) NOT NULL,
    mapping_hash        VARCHAR(64),
    findings_current    BOOLEAN      NOT NULL,
    matrix_json         TEXT,
    created_at          TIMESTAMPTZ  NOT NULL
);
CREATE INDEX IF NOT EXISTS ix_correction_snapshots_team
    ON validation_correction_snapshots (team_id, created_at);
