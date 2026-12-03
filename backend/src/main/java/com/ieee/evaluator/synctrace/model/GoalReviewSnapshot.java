package com.ieee.evaluator.synctrace.model;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * The last completed AI goal review of one goal cluster, with a fingerprint of everything the
 * review was given (goal text, mapped components, their content and images, trace links, reached
 * stages). Re-running the analysis on an unchanged goal reuses these gaps instead of asking the
 * AI again, so the same mapping always gets the same status and issues.
 */
@Data
@Entity
@Table(name = "goal_review_snapshots",
    uniqueConstraints = @UniqueConstraint(columnNames = {"team_code", "goal_id"}))
public class GoalReviewSnapshot {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "team_code", nullable = false, length = 120)
    private String teamCode;

    /** The goal cluster's id (its General goal). */
    @Column(name = "goal_id", nullable = false)
    private Long goalId;

    /** SHA-256 of the review's inputs. */
    @Column(name = "input_key", nullable = false, length = 64)
    private String inputKey;

    /** The review's gaps as JSON. */
    @Column(name = "gaps_json", columnDefinition = "TEXT")
    private String gapsJson;

    private LocalDateTime reviewedAt;
}
