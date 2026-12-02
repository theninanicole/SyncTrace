package com.ieee.evaluator.synctrace.model;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * One link in a team's shared staged mapping chain (e.g. goal → UC-01 in PROPOSAL_SRS,
 * goal → SD-09 in SRS_SDD, SD-09 → LoginService.java in SDD_IMPLEMENTATION). In PROPOSAL_SRS
 * and in the stages mapped per SMART Goal (SRS_SDD, SRS_STD, SRS_SPMP) sourceId is a SmartGoal
 * id; in SDD_IMPLEMENTATION both ends are TraceComponent ids. See {@link #sourceKind}.
 */
@Data
@Entity
@Table(name = "staged_trace_mappings", uniqueConstraints = {
    @UniqueConstraint(columnNames = {"team_code", "stage", "source_id", "target_id"})
})
public class StagedTraceMapping {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "team_code", nullable = false)
    private String teamCode;

    @Column(name = "stage", nullable = false, length = 40)
    private String stage;

    @Column(name = "source_id", nullable = false)
    private Long sourceId;

    @Column(name = "target_id", nullable = false)
    private Long targetId;

    /**
     * "GOAL" when sourceId is a SmartGoal id in a goal-mapped stage (SRS_SDD, SRS_STD, SRS_SPMP).
     * Null on PROPOSAL_SRS (always a goal) and SDD_IMPLEMENTATION (a component), and on older
     * SRS_* links whose source was an SRS component; those are converted to goal links once at
     * startup (StagedMappingService.convertLegacyGoalStageLinks).
     */
    @Column(name = "source_kind", length = 20)
    private String sourceKind;

    public static final String SOURCE_GOAL = "GOAL";

    @Column(name = "created_by")
    private String createdBy;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "origin", length = 20)
    private Origin origin = Origin.MANUAL;

    public Origin effectiveOrigin() {
        return origin == null ? Origin.MANUAL : origin;
    }

    public enum Origin {
        MANUAL, AI_ACCEPTED, AI_EDITED
    }
}
