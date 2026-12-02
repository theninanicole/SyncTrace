package com.ieee.evaluator.synctrace.validation.model;

import jakarta.persistence.*;
import lombok.Data;

import java.time.Instant;

/**
 * One Confirmed / Dismissed decision on a continuity gap finding (REQ-309, target T4).
 * Append-only: a new decision by the same role revokes the previous one, and undo revokes
 * without deleting, so the full history stays. The finding itself is copied in because
 * findings are deleted and regenerated on every analysis run.
 */
@Data
@Entity
@Table(name = "continuity_finding_reviews")
public class FindingReview {

    public static final String CONFIRMED = "CONFIRMED";
    public static final String DISMISSED = "DISMISSED";
    public static final String TEACHER = "TEACHER";
    public static final String STUDENT = "STUDENT";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "team_id", nullable = false, length = 120)
    private String teamId;

    /** Identifies the same gap across analysis runs; see FindingFingerprint. */
    @Column(name = "fingerprint", nullable = false, length = 64)
    private String fingerprint;

    @Column(name = "finding_id")
    private Long findingId;

    @Column(name = "analysis_run_id", length = 64)
    private String analysisRunId;

    @Column(name = "goal_id")
    private Long goalId;

    @Column(name = "doc_type_from", length = 20)
    private String docTypeFrom;

    @Column(name = "doc_type_to", length = 20)
    private String docTypeTo;

    @Column(name = "severity", length = 10)
    private String severity;

    @Column(name = "description", columnDefinition = "TEXT")
    private String description;

    @Column(name = "decision", nullable = false, length = 10)
    private String decision;

    @Column(name = "reason", length = 500)
    private String reason;

    @Column(name = "reviewer_user_id", length = 64)
    private String reviewerUserId;

    /** Shown in the Issues panel only; never written to metric exports. */
    @Column(name = "reviewer_email", length = 255)
    private String reviewerEmail;

    @Column(name = "reviewer_role", nullable = false, length = 10)
    private String reviewerRole;

    @Column(name = "decided_at", nullable = false)
    private Instant decidedAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "revoked_by_user_id", length = 64)
    private String revokedByUserId;

    public boolean isActive() {
        return revokedAt == null;
    }

    public boolean isTeacher() {
        return TEACHER.equals(reviewerRole);
    }
}
