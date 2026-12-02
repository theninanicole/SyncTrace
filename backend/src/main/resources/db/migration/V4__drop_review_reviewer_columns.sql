-- Finding reviews no longer record who made or undid a decision: one shared decision per gap,
-- and the latest is final whoever made it. reviewer_email and reviewer_role were dropped by hand
-- on the shared database; run the rest there too (safe to re-run).
ALTER TABLE continuity_finding_reviews DROP COLUMN IF EXISTS reviewer_email;
ALTER TABLE continuity_finding_reviews DROP COLUMN IF EXISTS reviewer_role;
ALTER TABLE continuity_finding_reviews DROP COLUMN IF EXISTS reviewer_user_id;
ALTER TABLE continuity_finding_reviews DROP COLUMN IF EXISTS revoked_by_user_id;
