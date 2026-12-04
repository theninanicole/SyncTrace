-- T2 is goal-based, and v2 is the team's newest Analyze version whose links differ from v1's.
-- The v1 → v2 line compares v2 on v1's stages, so each coverage version stores how many of its
-- goals are fully covered in every stage v1 had started. Hibernate adds the column
-- (ddl-auto=update); this file is for the record. Older versions keep NULL and show no comparison.
ALTER TABLE validation_goal_coverage_versions ADD COLUMN IF NOT EXISTS goals_complete_on_v1_stages integer;

-- "Finish correction" was removed: validation_correction_snapshots is no longer read or written.
-- It is kept as history; drop it by hand if it is not wanted:
-- DROP TABLE IF EXISTS validation_correction_snapshots;
