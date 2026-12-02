-- Measurable SMART Goal targets (T1–T7). See docs/validation-metrics.md.
-- Same defensive style as V1: works whether Hibernate (ddl-auto=update) or Flyway runs first.

-- ── Findings remember which analysis run produced them ──────────────────────
-- continuity_findings is created by Hibernate; on a fresh database it does not exist yet when
-- Flyway runs, and Hibernate adds the column itself from the entity.
ALTER TABLE IF EXISTS continuity_findings ADD COLUMN IF NOT EXISTS analysis_run_id VARCHAR(64);

-- ── T4 gap-detection precision: review decisions on findings (REQ-309) ──────
-- Append-only. Findings are deleted and regenerated on every analysis run, so each decision
-- keeps a copy of the finding it was made on plus a fingerprint that identifies the same gap
-- in later runs (decisions carry forward to it). Undo sets revoked_at; rows are never deleted.
CREATE TABLE IF NOT EXISTS continuity_finding_reviews (
    id                   BIGSERIAL PRIMARY KEY,
    team_id              VARCHAR(120) NOT NULL,
    fingerprint          VARCHAR(64)  NOT NULL,
    finding_id           BIGINT,
    analysis_run_id      VARCHAR(64),
    goal_id              BIGINT,
    doc_type_from        VARCHAR(20),
    doc_type_to          VARCHAR(20),
    severity             VARCHAR(10),
    description          TEXT,
    decision             VARCHAR(10)  NOT NULL CHECK (decision IN ('CONFIRMED', 'DISMISSED')),
    reason               VARCHAR(500),
    reviewer_user_id     VARCHAR(64),
    reviewer_email       VARCHAR(255),
    reviewer_role        VARCHAR(10)  NOT NULL CHECK (reviewer_role IN ('TEACHER', 'STUDENT')),
    decided_at           TIMESTAMPTZ  NOT NULL,
    revoked_at           TIMESTAMPTZ,
    revoked_by_user_id   VARCHAR(64)
);
CREATE INDEX IF NOT EXISTS ix_finding_reviews_team_fingerprint
    ON continuity_finding_reviews (lower(team_id), fingerprint);
CREATE INDEX IF NOT EXISTS ix_finding_reviews_decided_at ON continuity_finding_reviews (decided_at);

-- ── T6 teacher monitoring and review time (REQ-407) ─────────────────────────
CREATE TABLE IF NOT EXISTS validation_review_sessions (
    id                BIGSERIAL PRIMARY KEY,
    team_id           VARCHAR(120) NOT NULL,
    teacher_user_id   VARCHAR(64)  NOT NULL,
    started_at        TIMESTAMPTZ  NOT NULL,
    last_activity_at  TIMESTAMPTZ  NOT NULL,
    last_heartbeat_at TIMESTAMPTZ  NOT NULL,
    ended_at          TIMESTAMPTZ,
    end_reason        VARCHAR(12)  CHECK (end_reason IN ('left', 'team_switch', 'export', 'idle', 'stale')),
    duration_ms       BIGINT,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS ix_review_sessions_team_time
    ON validation_review_sessions (lower(team_id), started_at);
CREATE INDEX IF NOT EXISTS ix_review_sessions_open
    ON validation_review_sessions (teacher_user_id) WHERE ended_at IS NULL;

-- ── T2 SMART Goal coverage, snapshotted at each Save Mapping ────────────────
CREATE TABLE IF NOT EXISTS validation_goal_coverage (
    id                BIGSERIAL PRIMARY KEY,
    team_id           VARCHAR(120) NOT NULL,
    total_goals       INTEGER      NOT NULL,
    covered_goals     INTEGER      NOT NULL,
    coverage_pct      NUMERIC(5, 1),
    completed_stages  VARCHAR(120) NOT NULL DEFAULT '',
    saved_stage       VARCHAR(20),
    recorded_by       VARCHAR(64),
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS ix_goal_coverage_team_time
    ON validation_goal_coverage (lower(team_id), created_at);
