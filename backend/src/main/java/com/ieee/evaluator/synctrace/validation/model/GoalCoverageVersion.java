package com.ieee.evaluator.synctrace.validation.model;

import com.ieee.evaluator.synctrace.validation.service.MeasurableTargetsCalculator.GoalCoverage;
import jakarta.persistence.*;
import lombok.Data;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One version of a team's SMART Goal coverage (T2), saved after each team-wide Analyze run.
 * v1 is the team's first attempt; every later version is a correction, labelled against the
 * version before it the way the IEEE evaluator labels resubmissions. The newest version whose
 * links differ from v1's is the team's v2, the one T2 scores.
 */
@Data
@Entity
@Table(name = "validation_goal_coverage_versions",
    indexes = @Index(name = "ix_goal_coverage_versions_team", columnList = "team_id, version"))
public class GoalCoverageVersion {

    public static final String INITIAL = "INITIAL";
    public static final String IMPROVED = "IMPROVED";
    public static final String SAME = "SAME";
    public static final String WORSENED = "WORSENED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "team_id", nullable = false, length = 120)
    private String teamId;

    /** 1, 2, 3 … per team. */
    @Column(nullable = false)
    private int version;

    @Column(name = "analysis_run_id", length = 64)
    private String analysisRunId;

    @Column(nullable = false)
    private int goals;

    @Column(name = "active_stages", nullable = false)
    private int activeStages;

    @Column(name = "covered_cells", nullable = false)
    private int coveredCells;

    @Column(name = "total_cells", nullable = false)
    private int totalCells;

    @Column(name = "fully_covered_goals", nullable = false)
    private int fullyCoveredGoals;

    @Column(name = "partial_goals", nullable = false)
    private int partialGoals;

    @Column(name = "unmapped_goals", nullable = false)
    private int unmappedGoals;

    /** Covered goals per started stage, e.g. {@code SRS=5;SDD=1}. */
    @Column(name = "stage_coverage", nullable = false, length = 200)
    private String stageCoverage;

    /**
     * SHA-256 of the team's goal → component links when this version was saved; two versions
     * with the same hash had the same mapping, so a rerun without changes is not a correction.
     * Null on versions saved before the hash existed.
     */
    @Column(name = "mapping_hash", length = 64)
    private String mappingHash;

    /**
     * Goals fully covered in every stage the team's v1 had started, so a later version can be
     * compared with v1 like for like. Null on versions saved before it was stored.
     */
    @Column(name = "goals_complete_on_v1_stages")
    private Integer goalsCompleteOnV1Stages;

    /**
     * Covered goal-stage pairs in the stages the team's v1 had started, so a later version's
     * coverage can be compared with v1 like for like. Null on versions saved before it was stored.
     */
    @Column(name = "covered_cells_on_v1_stages")
    private Integer coveredCellsOnV1Stages;

    /** INITIAL, IMPROVED, SAME or WORSENED, against the previous version. */
    @Column(nullable = false, length = 10)
    private String status;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public GoalCoverage coverage() {
        return new GoalCoverage(goals, activeStages, coveredCells, totalCells,
            fullyCoveredGoals, partialGoals, unmappedGoals);
    }

    /** Coverage: covered goal-stage pairs ÷ (goals × started stages), percent. */
    public Double coveragePct() {
        return coverage().pct();
    }

    public Map<String, Integer> stageCoverageMap() {
        return parseStages(stageCoverage);
    }

    public static String formatStages(Map<String, Integer> byStage) {
        StringBuilder out = new StringBuilder();
        byStage.forEach((stage, covered) -> {
            if (!out.isEmpty()) out.append(';');
            out.append(stage).append('=').append(covered);
        });
        return out.toString();
    }

    public static Map<String, Integer> parseStages(String text) {
        Map<String, Integer> byStage = new LinkedHashMap<>();
        if (text == null || text.isBlank()) return byStage;
        for (String part : text.split(";")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            try {
                byStage.put(part.substring(0, eq).trim(), Integer.parseInt(part.substring(eq + 1).trim()));
            } catch (NumberFormatException ignored) {
                // a malformed entry is skipped rather than failing the whole history
            }
        }
        return byStage;
    }

    /**
     * Compares only the stages the previous version had, so starting a new stage (a new, mostly
     * empty column) never reads as WORSENED: IMPROVED when more of those cells are covered now,
     * WORSENED when fewer (links removed, or a goal dropped), otherwise SAME. No previous → INITIAL.
     */
    public static String label(Map<String, Integer> previous, Map<String, Integer> current) {
        if (previous == null) return INITIAL;
        int before = 0, now = 0;
        for (Map.Entry<String, Integer> stage : previous.entrySet()) {
            before += stage.getValue();
            now += current.getOrDefault(stage.getKey(), 0);
        }
        if (now > before) return IMPROVED;
        if (now < before) return WORSENED;
        return SAME;
    }
}
