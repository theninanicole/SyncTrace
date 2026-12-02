-- SMART Goal coverage (target T2) is owned by another module; V2 created this table before that
-- was decided. Nothing reads or writes it, so it is removed.
DROP INDEX IF EXISTS ix_goal_coverage_team_time;
DROP TABLE IF EXISTS validation_goal_coverage;
