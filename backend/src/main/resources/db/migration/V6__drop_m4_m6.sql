-- M4 (mapping stage time) and M6 (continuity analysis run time) are no longer measured: they are
-- not measurable targets. Run by hand on the shared database AFTER the build without the M4/M6
-- code is deployed (an older build still running would recreate the tables through Hibernate).
-- Back up first if the old numbers may be wanted later. Safe to re-run.

-- M4 stage sessions.
DROP TABLE IF EXISTS validation_stage_sessions;
-- The old per-metric summary (M1–M8), written after every event but never read.
DROP TABLE IF EXISTS validation_team_summary;
-- M6 runs (gap detection, recommendations, source-code alignment). T1 (M1–M3) and T7 (M8) rows stay.
DELETE FROM validation_events WHERE metric_code = 'M6';
