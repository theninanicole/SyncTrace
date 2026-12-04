package com.ieee.evaluator.synctrace.validation.model;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

/**
 * One visit by a teacher to a team's results page, opened from the Overview (REQ-407, T6).
 * Sessions of one teacher on one team that are at most the review gap apart form one review.
 *
 * <p>Rows with no {@link #page} were recorded before sessions were tagged: they may come from the
 * standalone Traceability Results page and their time includes idle time, so T6 leaves them out
 * (they stay in the table and the export).
 */
@Getter
@Setter
@Entity
@Table(name = "validation_review_sessions")
public class ReviewSession extends HeartbeatSession {

    /** The team's dedicated results page, opened from the Overview. */
    public static final String TEAM_RESULTS = "team_results";

    @Column(name = "team_id", nullable = false, length = 120)
    private String teamId;

    /** Where the session was recorded; null = before tagging (page unknown, not counted). */
    @Column(name = "page", length = 20)
    private String page;

    public boolean isTagged() {
        return TEAM_RESULTS.equals(page);
    }
}
