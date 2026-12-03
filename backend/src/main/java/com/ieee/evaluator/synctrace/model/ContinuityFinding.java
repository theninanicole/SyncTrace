package com.ieee.evaluator.synctrace.model;

import com.ieee.evaluator.synctrace.model.TraceComponent.DocType;
import jakarta.persistence.*;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@Entity
@Table(name = "continuity_findings")
public class ContinuityFinding {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String teamCode;

    @Column(name = "goalId")
    private Long goalId;

    @Enumerated(EnumType.STRING)
    private DocType docTypeFrom;

    @Enumerated(EnumType.STRING)
    private DocType docTypeTo;

    @Enumerated(EnumType.STRING)
    private Severity severity;

    @Column(columnDefinition = "TEXT")
    private String description;

    private LocalDateTime detectedAt;

    /** The analysis run that produced this finding (REQ-309: decisions record their run). */
    @Column(name = "analysis_run_id", length = 64)
    private String analysisRunId;

    /**
     * Review state of this gap (its one shared decision), attached when findings are
     * served. Not stored here: decisions live in continuity_finding_reviews and survive re-runs.
     */
    @Transient
    private Object review;

    /**
     * Kind of gap (TraceabilityClusterService.GapCategory): UNMAPPED_GOAL, MISSING_STAGE,
     * MISSING_REQUIREMENT, CONTRADICTION, DOWNSTREAM_OMISSION, IMPLEMENTATION_GAP,
     * REVIEW_INCOMPLETE. Null on findings saved before categories existed. Stored as text, not
     * an enum column, so adding a category never needs a schema change.
     */
    @Column(name = "gap_category", length = 40)
    private String category;

    /** Codes of the components an AI finding is about (e.g. "UC-09,SD-09"), sorted; else null. */
    @Column(name = "gap_components", length = 500)
    private String components;

    public enum Severity {
        LOW, MEDIUM, HIGH, CRITICAL
    }
}
