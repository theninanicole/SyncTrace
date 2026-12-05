-- T2 coverage counts goal-stage pairs: covered pairs ÷ (goals × reached stages). The v1 → v2 line
-- compares v2 on v1's stages, so each coverage version stores how many of its goal-stage pairs
-- in v1's stages are covered. Hibernate adds the column (ddl-auto=update); this file is for the
-- record. Older versions keep NULL and show no comparison.
ALTER TABLE validation_goal_coverage_versions ADD COLUMN IF NOT EXISTS covered_cells_on_v1_stages integer;
