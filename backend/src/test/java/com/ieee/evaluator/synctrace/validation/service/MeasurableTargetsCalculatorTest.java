package com.ieee.evaluator.synctrace.validation.service;

import com.ieee.evaluator.synctrace.validation.config.ValidationProperties;
import com.ieee.evaluator.synctrace.validation.model.AnalysisCoverage;
import com.ieee.evaluator.synctrace.validation.model.ReviewSession;
import com.ieee.evaluator.synctrace.validation.model.ValidationEvent;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Run-time aggregation (T1, T6, T7) and diagnosis coverage (T5). */
class MeasurableTargetsCalculatorTest {

    private static final Instant T0 = Instant.parse("2026-11-25T01:00:00Z");
    private final MeasurableTargetsCalculator calculator = new MeasurableTargetsCalculator(ValidationProperties.defaults());
    private long nextId = 1;

    private ValidationEvent event(String metric, long durationMs, String status, int minute) {
        ValidationEvent e = new ValidationEvent();
        e.setId(nextId++);
        e.setTeamId("TEAM-A");
        e.setMetricCode(metric);
        e.setDurationMs(durationMs);
        e.setStatus(status);
        e.setStartedAt(T0.plusSeconds(60L * minute));
        e.setEndedAt(e.getStartedAt().plusMillis(durationMs));
        return e;
    }

    // ── Run-time aggregation ────────────────────────────────────────────────

    @Test
    void runTimesReportLatestAverageMaxAndRunsOverTheLimit() {
        TargetSummary t1 = calculator.runTimes(List.of(
            event("M1", 12_000, ValidationEvent.SUCCESS, 1),
            event("M2", 4_000, ValidationEvent.SUCCESS, 2),
            event("M3", 310_000, ValidationEvent.SUCCESS, 3),
            event("M3", 8_000, ValidationEvent.SUCCESS, 4)));

        assertEquals(4, t1.getCount());
        assertEquals(8_000, t1.getLatestMs(), "latest by start time");
        assertEquals(83_500, t1.getAverageMs());
        assertEquals(310_000, t1.getMaxMs());
        assertEquals(1, t1.getOverLimit());
        assertEquals(75.0, t1.getPctWithinTarget());
        assertEquals(Boolean.FALSE, t1.getTargetMet(), "each run must be within 5 min");

        assertEquals(3, t1.getBreakdown().size());
        TargetSummary ingestion = t1.getBreakdown().get(2);
        assertEquals("M3", ingestion.getCode());
        assertEquals(2, ingestion.getCount());
        assertEquals(1, ingestion.getOverLimit());
        assertEquals(159_000, ingestion.getAverageMs());
    }

    @Test
    void aFailedRunIsNeverWithinTargetEvenWhenFast() {
        TargetSummary t1 = calculator.runTimes(List.of(
            event("M1", 2_000, ValidationEvent.SUCCESS, 1),
            event("M1", 1_000, ValidationEvent.FAILED, 2)));
        assertEquals(1, t1.getFailed());
        assertEquals(0, t1.getOverLimit());
        assertEquals(Boolean.FALSE, t1.getTargetMet());
    }

    @Test
    void noRunsIsNoDataNotAFailure() {
        TargetSummary t1 = calculator.runTimes(List.of());
        assertEquals(0, t1.getCount());
        assertNull(t1.getLatestMs());
        assertNull(t1.getTargetMet());
    }

    @Test
    void exportTimesAreGroupedPerFormat() {
        ValidationEvent pdf = event("M8", 3_000, ValidationEvent.SUCCESS, 1);
        pdf.setExportFormat("pdf");
        ValidationEvent csv = event("M8", 500, ValidationEvent.SUCCESS, 2);
        csv.setExportFormat("csv");
        ValidationEvent slowPdf = event("M8", 11_000, ValidationEvent.SUCCESS, 3);
        slowPdf.setExportFormat("pdf");

        TargetSummary t7 = calculator.exports(List.of(pdf, csv, slowPdf, event("M1", 1, ValidationEvent.SUCCESS, 4)));

        assertEquals(3, t7.getCount(), "only M8 events are exports");
        assertEquals(11_000, t7.getMaxMs());
        assertEquals(1, t7.getOverLimit());
        assertEquals(Boolean.FALSE, t7.getTargetMet());
        assertEquals(List.of("CSV", "PDF"), t7.getBreakdown().stream().map(TargetSummary::getCode).toList());
        assertEquals(2, t7.getBreakdown().get(1).getCount());
    }

    @Test
    void reviewSessionsUseFinishedSessionsAndCountOpenOnesAsInProgress() {
        ReviewSession short1 = session(T0, 6), long1 = session(T0.plusSeconds(3600), 14);
        ReviewSession open = new ReviewSession();
        open.setStartedAt(T0.plusSeconds(7200));
        open.setLastActivityAt(T0.plusSeconds(7260));
        open.setLastHeartbeatAt(T0.plusSeconds(7260));

        TargetSummary t6 = calculator.reviewSessions(List.of(short1, long1, open), T0.plusSeconds(7290));

        assertEquals(2, t6.getCount());
        assertEquals(14 * 60_000, t6.getLatestMs());
        assertEquals(10 * 60_000, t6.getAverageMs());
        assertEquals(1, t6.getOverLimit());
        assertEquals(Boolean.FALSE, t6.getTargetMet());
        assertEquals(1, t6.getDetails().get("inProgress"));
    }

    private static ReviewSession session(Instant start, int minutes) {
        ReviewSession s = new ReviewSession();
        s.setStartedAt(start);
        s.setLastActivityAt(start.plusSeconds(60L * minutes));
        s.setLastHeartbeatAt(start.plusSeconds(60L * minutes));
        s.end(start.plusSeconds(60L * minutes), ReviewSession.LEFT);
        return s;
    }

    // ── Diagnosis coverage (T5) ─────────────────────────────────────────────

    private static AnalysisCoverage run(int detected, int provisional, int both, int minute) {
        AnalysisCoverage c = new AnalysisCoverage();
        c.setTeamId("TEAM-A");
        c.setAnalysisRunId("run-" + minute);
        c.setGapsDetected(detected);
        c.setGapsProvisional(provisional);
        c.setGapsWithBoth(both);
        c.setCreatedAt(T0.plusSeconds(60L * minute));
        return c;
    }

    @Test
    void diagnosisCoverageOfOneRunIsGapsWithBothOverAllGaps() {
        assertEquals(75.0, MeasurableTargetsCalculator.diagnosisCoverage(run(4, 0, 3, 1)));
        assertEquals(100.0, MeasurableTargetsCalculator.diagnosisCoverage(run(5, 1, 4, 1)), "provisional gaps excluded");
        assertNull(MeasurableTargetsCalculator.diagnosisCoverage(run(0, 0, 0, 1)), "nothing to explain");
    }

    @Test
    void diagnosisCoveragePoolsRunsWithGapsAndShowsTheLatestRun() {
        TargetSummary t5 = calculator.diagnosisCoverage(List.of(run(4, 0, 4, 1), run(0, 0, 0, 2), run(4, 0, 2, 3)));
        assertEquals(2, t5.getCount(), "the run without gaps is not counted");
        assertEquals(75.0, t5.getValuePct());
        assertEquals(50.0, t5.getDetails().get("latestRunPct"));
        assertEquals(Boolean.FALSE, t5.getTargetMet(), "target is 100%");

        TargetSummary complete = calculator.diagnosisCoverage(List.of(run(3, 0, 3, 1)));
        assertEquals(Boolean.TRUE, complete.getTargetMet());
        assertNull(calculator.diagnosisCoverage(List.of()).getTargetMet());
    }

    // ── T2 goal coverage ────────────────────────────────────────────────────

    private static com.ieee.evaluator.synctrace.service.TraceabilityClusterService.GoalCluster row(long goalId,
            com.ieee.evaluator.synctrace.model.TraceComponent.DocType... mapped) {
        com.ieee.evaluator.synctrace.model.SmartGoal goal = new com.ieee.evaluator.synctrace.model.SmartGoal();
        goal.setId(goalId);
        java.util.Map<com.ieee.evaluator.synctrace.model.TraceComponent.DocType,
            List<com.ieee.evaluator.synctrace.model.TraceComponent>> cells = new java.util.EnumMap<>(
                com.ieee.evaluator.synctrace.model.TraceComponent.DocType.class);
        // Every required kind of each stage, so the stage counts as covered.
        for (var docType : mapped) {
            var kinds = com.ieee.evaluator.synctrace.service.TraceabilityClusterService.requiredKinds(docType);
            cells.put(docType, kinds.isEmpty()
                ? List.of(new com.ieee.evaluator.synctrace.model.TraceComponent())
                : kinds.stream().map(kind -> {
                    var component = new com.ieee.evaluator.synctrace.model.TraceComponent();
                    component.setArtifactKind(kind);
                    return component;
                }).toList());
        }
        return new com.ieee.evaluator.synctrace.service.TraceabilityClusterService.GoalCluster(goal, List.of(), cells);
    }

    @Test
    void goalCoverageCountsOnlyTheStagesTheTeamHasStarted() {
        var SRS = com.ieee.evaluator.synctrace.model.TraceComponent.DocType.SRS;
        var SDD = com.ieee.evaluator.synctrace.model.TraceComponent.DocType.SDD;
        // Two active stages (SRS, SDD); STD/SPMP/code not started, so they are not counted as missing.
        var coverage = MeasurableTargetsCalculator.GoalCoverage.of(
            List.of(row(1, SRS, SDD), row(2, SRS), row(3)), java.util.EnumSet.of(SRS, SDD));

        assertEquals(3, coverage.goals());
        assertEquals(3, coverage.coveredCells());
        assertEquals(6, coverage.totalCells());
        assertEquals(1, coverage.fullyCoveredGoals());
        assertEquals(1, coverage.partialGoals());
        assertEquals(1, coverage.unmappedGoals());

        TargetSummary t2 = calculator.goalCoverage(coverage);
        assertEquals(MeasurableTargetsCalculator.T2, t2.getCode());
        assertEquals(50.0, t2.getValuePct());
        assertEquals(90.0, t2.getTarget());
        assertEquals(Boolean.FALSE, t2.getTargetMet());
    }

    @Test
    void aGoalMissingARequiredComponentIsNotFullyCovered() {
        var SRS = com.ieee.evaluator.synctrace.model.TraceComponent.DocType.SRS;
        var SDD = com.ieee.evaluator.synctrace.model.TraceComponent.DocType.SDD;
        var complete = row(1, SRS, SDD);
        // Same goal, but its SDD has no sequence diagram.
        var cells = new java.util.EnumMap<>(complete.componentsByDocType());
        cells.put(SDD, complete.components(SDD).stream()
            .filter(c -> c.getArtifactKind() != com.ieee.evaluator.synctrace.model.ArtifactKind.SEQUENCE).toList());
        var missingSequence = new com.ieee.evaluator.synctrace.service.TraceabilityClusterService.GoalCluster(
            complete.primary(), List.of(), cells);

        var coverage = MeasurableTargetsCalculator.GoalCoverage.of(List.of(missingSequence), java.util.EnumSet.of(SRS, SDD));
        assertEquals(1, coverage.coveredCells());
        assertEquals(0, coverage.fullyCoveredGoals());
        assertEquals(1, coverage.partialGoals());
        assertEquals(0, coverage.unmappedGoals());
    }

    private static com.ieee.evaluator.synctrace.model.ContinuityFinding gap(long goalId, String category,
            com.ieee.evaluator.synctrace.model.TraceComponent.DocType to) {
        var finding = new com.ieee.evaluator.synctrace.model.ContinuityFinding();
        finding.setGoalId(goalId);
        finding.setCategory(category);
        finding.setDocTypeTo(to);
        return finding;
    }

    @Test
    void aStageCountsOnlyWhenItsComponentsRealizeTheGoal() {
        var SRS = com.ieee.evaluator.synctrace.model.TraceComponent.DocType.SRS;
        var SDD = com.ieee.evaluator.synctrace.model.TraceComponent.DocType.SDD;
        var stages = java.util.EnumSet.of(SRS, SDD);
        var rows = List.of(row(1, SRS, SDD), row(2, SRS, SDD), row(3, SRS, SDD));
        var open = List.of(
            gap(1, "UNRELATED_COMPONENT", SDD),        // G1: a mapped design is about another feature
            gap(2, "DOWNSTREAM_OMISSION", SDD),        // G2: no design carries one of its transactions
            gap(2, "MISSING_COMPONENT", SDD));         // rule gaps are judged by the kinds themselves
        var coverage = MeasurableTargetsCalculator.GoalCoverage.of(rows, stages, open);
        assertEquals(4, coverage.coveredCells(), "G1 SRS, G2 SRS, G3 SRS + SDD");
        assertEquals(1, coverage.fullyCoveredGoals());
        assertEquals(2, coverage.partialGoals());
        assertEquals(java.util.Map.of("SRS", 3, "SDD", 1),
            MeasurableTargetsCalculator.GoalCoverage.coveredByStage(rows, stages, open));

        // A goal whose AI review didn't finish can't be confirmed in any stage.
        var incomplete = MeasurableTargetsCalculator.GoalCoverage.of(List.of(row(1, SRS)),
            java.util.EnumSet.of(SRS), List.of(gap(1, "REVIEW_INCOMPLETE", SRS)));
        assertEquals(0, incomplete.coveredCells());
        assertEquals(1, incomplete.partialGoals());
    }

    @Test
    void goalCoverageMeetsTheTargetAtNinetyPercentAndHasNoDataWithoutAMatrix() {
        var SRS = com.ieee.evaluator.synctrace.model.TraceComponent.DocType.SRS;
        var full = MeasurableTargetsCalculator.GoalCoverage.of(List.of(row(1, SRS), row(2, SRS)), java.util.EnumSet.of(SRS));
        assertEquals(Boolean.TRUE, calculator.goalCoverage(full).getTargetMet());
        assertNull(calculator.goalCoverage(MeasurableTargetsCalculator.GoalCoverage.NONE).getTargetMet());

        // Pooled teams add up their cells.
        var pooled = full.plus(MeasurableTargetsCalculator.GoalCoverage.of(List.of(row(3)), java.util.EnumSet.of(SRS)));
        assertEquals(66.7, calculator.goalCoverage(pooled).getValuePct());
    }

    @Test
    void teamsThatHaveNotStartedAnyStageAreLeftOut() {
        var SRS = com.ieee.evaluator.synctrace.model.TraceComponent.DocType.SRS;
        var notStarted = MeasurableTargetsCalculator.GoalCoverage.of(List.of(row(1), row(2), row(3)),
            java.util.EnumSet.noneOf(com.ieee.evaluator.synctrace.model.TraceComponent.DocType.class));
        assertEquals(MeasurableTargetsCalculator.GoalCoverage.NONE, notStarted);
        assertNull(calculator.goalCoverage(notStarted).getTargetMet());

        // Pooled with a started team, only the started team's goals and cells count.
        var started = MeasurableTargetsCalculator.GoalCoverage.of(List.of(row(4, SRS), row(5)), java.util.EnumSet.of(SRS));
        var pooled = started.plus(notStarted);
        assertEquals(2, pooled.goals());
        assertEquals(1, pooled.unmappedGoals());
        assertEquals(50.0, calculator.goalCoverage(pooled).getValuePct());
    }

    @Test
    void goalCoverageIsListedSecond() {
        List<TargetSummary> targets = calculator.withGoalCoverage(List.of(
            calculator.runTimes(List.of()), calculator.suggestions(List.of())), MeasurableTargetsCalculator.CoverageHistory.NONE);
        assertEquals(List.of("T1", "T2", "T3"), targets.stream().map(TargetSummary::getCode).toList());
    }

    // ── T2 version history ──────────────────────────────────────────────────

    private static com.ieee.evaluator.synctrace.validation.model.GoalCoverageVersion version(
            int number, String status, int covered, int total, String stages) {
        var v = new com.ieee.evaluator.synctrace.validation.model.GoalCoverageVersion();
        v.setTeamId("TEAM-A");
        v.setVersion(number);
        v.setStatus(status);
        v.setGoals(5);
        v.setActiveStages(total / 5);
        v.setCoveredCells(covered);
        v.setTotalCells(total);
        v.setStageCoverage(stages);
        v.setCreatedAt(T0.plusSeconds(60L * number));
        return v;
    }

    @Test
    void versionsAreLabelledAgainstThePreviousVersionsStages() {
        var label = (java.util.function.BiFunction<String, String, String>) (before, after) ->
            com.ieee.evaluator.synctrace.validation.model.GoalCoverageVersion.label(
                before == null ? null : com.ieee.evaluator.synctrace.validation.model.GoalCoverageVersion.parseStages(before),
                com.ieee.evaluator.synctrace.validation.model.GoalCoverageVersion.parseStages(after));

        assertEquals("INITIAL", label.apply(null, "SRS=3"));
        assertEquals("IMPROVED", label.apply("SRS=3", "SRS=5"));
        assertEquals("SAME", label.apply("SRS=5", "SRS=5"));
        assertEquals("WORSENED", label.apply("SRS=5", "SRS=4"));
        // Starting a new stage adds an empty column; it is not a step back.
        assertEquals("SAME", label.apply("SRS=5", "SRS=5;SDD=1"));
        assertEquals("IMPROVED", label.apply("SRS=5;SDD=1", "SRS=5;SDD=4"));
        // A stage that disappears (all its links removed) counts as zero.
        assertEquals("WORSENED", label.apply("SRS=5;SDD=1", "SRS=5"));
    }

    private static com.ieee.evaluator.synctrace.validation.model.GoalCoverageVersion version(
            int number, String status, int covered, int total, String stages, String hash) {
        var v = version(number, status, covered, total, stages);
        v.setMappingHash(hash);
        return v;
    }

    @Test
    void aTeamWithOnlyItsFirstVersionHasNoScore() {
        var initialOnly = MeasurableTargetsCalculator.CoverageHistory.of(
            List.of(version(1, "INITIAL", 5, 5, "SRS=5", "h1")), "h1");
        TargetSummary t2 = calculator.goalCoverage(initialOnly);
        assertNull(t2.getValuePct(), "no score until the mapping is updated and analyzed");
        assertNull(t2.getTargetMet());
        assertEquals(1, t2.getDetails().get("versions"));
        assertEquals(0, t2.getDetails().get("correctedTeams"));
        assertEquals(1, t2.getDetails().get("uncorrectedTeams"));
        assertEquals(0, t2.getDetails().get("awaitingAnalysisTeams"));
        assertEquals(1, ((List<?>) t2.getDetails().get("history")).size());
    }

    @Test
    void aMappingChangedSinceTheLastAnalysisHasNoScoreUntilItIsAnalyzed() {
        var versions = List.of(
            version(1, "INITIAL", 3, 5, "SRS=3", "h1"),
            version(2, "IMPROVED", 5, 5, "SRS=5", "h2"));
        // Links edited after v2: v2 no longer shows the mapping.
        TargetSummary stale = calculator.goalCoverage(MeasurableTargetsCalculator.CoverageHistory.of(versions, "h3"));
        assertNull(stale.getValuePct());
        assertEquals(1, stale.getDetails().get("awaitingAnalysisTeams"));
        assertEquals(0, stale.getDetails().get("uncorrectedTeams"));

        // v1's links edited but not analyzed yet: waiting for analysis, not "not updated".
        TargetSummary firstEdit = calculator.goalCoverage(MeasurableTargetsCalculator.CoverageHistory.of(
            List.of(version(1, "INITIAL", 3, 5, "SRS=3", "h1")), "h2"));
        assertEquals(1, firstEdit.getDetails().get("awaitingAnalysisTeams"));

        // Analyzed: v2 is current, so it is scored.
        TargetSummary current = calculator.goalCoverage(MeasurableTargetsCalculator.CoverageHistory.of(versions, "h2"));
        assertEquals(100.0, current.getValuePct());
        assertEquals(1, current.getDetails().get("correctedTeams"));
    }

    @Test
    void aRerunWithTheSameLinksIsNotACorrection() {
        var rerun = MeasurableTargetsCalculator.CoverageHistory.of(List.of(
            version(1, "INITIAL", 3, 5, "SRS=3", "h1"),
            version(2, "SAME", 3, 5, "SRS=3", "h1")));
        assertEquals(0, calculator.goalCoverage(rerun).getDetails().get("correctedTeams"));

        // Versions saved before the hash existed: a later version counts as a correction.
        var legacy = MeasurableTargetsCalculator.CoverageHistory.of(List.of(
            version(1, "INITIAL", 3, 5, "SRS=3"),
            version(2, "SAME", 3, 5, "SRS=3")));
        assertEquals(1, calculator.goalCoverage(legacy).getDetails().get("correctedTeams"));
    }

    @Test
    void goalCoverageIsTheLatestVersionComparedToV1OnV1sStages() {
        var corrected = MeasurableTargetsCalculator.CoverageHistory.of(List.of(
            version(1, "INITIAL", 3, 5, "SRS=3", "h1"),
            version(2, "IMPROVED", 5, 5, "SRS=5", "h2"),
            version(3, "SAME", 6, 10, "SRS=5;SDD=1", "h3"),
            version(4, "IMPROVED", 9, 10, "SRS=5;SDD=4", "h4")));
        TargetSummary t2 = calculator.goalCoverage(corrected);
        assertEquals(90.0, t2.getValuePct());
        assertEquals(Boolean.TRUE, t2.getTargetMet());
        assertEquals(60.0, t2.getDetails().get("initialPct"));
        assertEquals(100.0, t2.getDetails().get("latestOnInitialStagesPct"), "SRS only, as v1 had");
        assertEquals("IMPROVED", t2.getDetails().get("latestStatus"));
        assertEquals(4, t2.getDetails().get("versions"));
        assertEquals(1, t2.getDetails().get("correctedTeams"));

        // Pooled with a team not updated since v1: it adds no cells, only to the team counts.
        var uncorrected = MeasurableTargetsCalculator.CoverageHistory.of(
            List.of(version(1, "INITIAL", 0, 5, "SRS=0", "x1")));
        TargetSummary pooled = calculator.goalCoverage(corrected.plus(uncorrected));
        assertEquals(90.0, pooled.getValuePct());
        assertEquals(2, pooled.getDetails().get("teams"));
        assertEquals(1, pooled.getDetails().get("correctedTeams"));
        assertEquals(1, pooled.getDetails().get("uncorrectedTeams"));
        assertFalse(pooled.getDetails().containsKey("history"), "the pooled row has no single history");
    }
}
