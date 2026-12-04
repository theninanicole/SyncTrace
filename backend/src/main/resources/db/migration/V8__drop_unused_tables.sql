-- Drops tables the current build no longer maps, reads or writes. Run by hand on the shared
-- database AFTER this build is deployed: an older build still running would recreate the M4 and
-- summary tables through Hibernate (ddl-auto=update). Back up first if the old data may be wanted.
-- Safe to re-run.

BEGIN;

-- M4 stage sessions (mapping stage time is no longer measured). Also in V6.
DROP TABLE IF EXISTS validation_stage_sessions;

-- Old per-metric summary, written after every event but never read. Also in V6.
DROP TABLE IF EXISTS validation_team_summary;

-- "Finish correction" snapshots: the feature was removed and nothing reads or writes them (see V7).
DROP TABLE IF EXISTS validation_correction_snapshots;

-- Goal coverage table replaced by validation_goal_coverage_versions; already dropped by V3.
DROP TABLE IF EXISTS validation_goal_coverage;

COMMIT;
