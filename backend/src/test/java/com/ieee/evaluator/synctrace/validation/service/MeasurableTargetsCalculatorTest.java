package com.ieee.evaluator.synctrace.validation.service;

import com.ieee.evaluator.synctrace.validation.config.ValidationProperties;
import com.ieee.evaluator.synctrace.validation.model.AnalysisCoverage;
import com.ieee.evaluator.synctrace.validation.model.OverviewSession;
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

    // ── Review time (T6) ────────────────────────────────────────────────────

    @Test
    void sessionsWithinTheReviewGapFormOneReview() {
        // Team page 5 min, back to the Overview, team page again 20 min later: one review.
        ReviewSession first = session("t1", "TEAM-A", 0, 6, 5);
        ReviewSession second = session("t1", "TEAM-A", 26, 31, 4);
        // 40 minutes after that: a new review.
        ReviewSession third = session("t1", "TEAM-A", 71, 74, 3);
        // Another teacher on the same team: a separate review.
        ReviewSession other = session("t2", "TEAM-A", 1, 3, 2);

        List<MeasurableTargetsCalculator.Review> reviews = MeasurableTargetsCalculator.reviews(
            List.of(third, other, second, first), T0.plusSeconds(86_400), ValidationProperties.defaults().review());

        assertEquals(List.of(9 * 60_000L, 2 * 60_000L, 3 * 60_000L),
            reviews.stream().map(MeasurableTargetsCalculator.Review::activeMs).toList());
        assertEquals(2, reviews.get(0).sessions());
    }

    @Test
    void metIsDecidedByTheAverageReviewTime() {
        // 6 + 14 min: average 10 min is within the limit, though one review is over it.
        TargetSummary t6 = calculator.reviewSessions(List.of(
            session("t1", "TEAM-A", 0, 6, 6), session("t1", "TEAM-A", 60, 74, 14)), List.of(), false, T0.plusSeconds(86_400));

        assertEquals(2, t6.getCount());
        assertEquals(14 * 60_000L, t6.getLatestMs());
        assertEquals(10 * 60_000L, t6.getAverageMs());
        assertEquals(14 * 60_000L, t6.getMaxMs());
        assertEquals(1, t6.getOverLimit());
        assertEquals(Boolean.TRUE, t6.getTargetMet());
        assertNull(t6.getPctWithinTarget());

        TargetSummary over = calculator.reviewSessions(List.of(
            session("t1", "TEAM-A", 0, 12, 11)), List.of(), false, T0.plusSeconds(86_400));
        assertEquals(Boolean.FALSE, over.getTargetMet());
    }

    @Test
    void untaggedSessionsAreExcludedAndCounted() {
        ReviewSession legacy = session("t1", "TEAM-A", 0, 36, 0);
        legacy.setPage(null);
        legacy.setActiveMs(null);

        TargetSummary t6 = calculator.reviewSessions(List.of(legacy, session("t1", "TEAM-A", 60, 64, 4)),
            List.of(), false, T0.plusSeconds(86_400));

        assertEquals(1, t6.getCount());
        assertEquals(4 * 60_000L, t6.getMaxMs());
        assertEquals(1, t6.getDetails().get("untaggedExcluded"));
    }

    @Test
    void aReviewStillBeatingIsInProgress() {
        ReviewSession done = session("t1", "TEAM-A", 0, 5, 5);
        ReviewSession live = session("t1", "TEAM-B", 100, 104, 4);
        live.setEndedAt(null);

        TargetSummary t6 = calculator.reviewSessions(List.of(done, live), List.of(), false, T0.plusSeconds(104 * 60 + 20));

        assertEquals(1, t6.getCount());
        assertEquals(1, t6.getDetails().get("inProgress"));
    }

    @Test
    void pooledT6NeedsTheMinimumTeamsAndShowsOverviewTime() {
        OverviewSession visit = new OverviewSession();
        visit.setActiveMs(90_000L);
        Instant later = T0.plusSeconds(86_400);
        List<ReviewSession> twoTeams = List.of(session("t1", "TEAM-A", 0, 5, 5), session("t1", "TEAM-B", 10, 14, 4));

        TargetSummary notYet = calculator.reviewSessions(twoTeams, List.of(visit, new OverviewSession()), true, later);
        assertNull(notYet.getTargetMet());
        assertEquals(true, notYet.getDetails().get("notYetMeasurable"));
        assertEquals(3, notYet.getDetails().get("minTeams"));
        assertEquals(90_000L, notYet.getDetails().get("overviewMs"));
        assertEquals(45_000L, notYet.getDetails().get("overviewAverageMs"));
        assertEquals(2, notYet.getDetails().get("overviewSessions"));
        // Overview time is not added to any review.
        assertEquals(Math.round(4.5 * 60_000), notYet.getAverageMs());

        List<ReviewSession> threeTeams = new java.util.ArrayList<>(twoTeams);
        threeTeams.add(session("t1", "TEAM-C", 20, 23, 3));
        TargetSummary measured = calculator.reviewSessions(threeTeams, List.of(), true, later);
        assertEquals(Boolean.TRUE, measured.getTargetMet());
        assertNull(measured.getDetails().get("notYetMeasurable"));
    }

    /** A finished, tagged session from minute {@code start} to {@code end} with {@code activeMin} active. */
    private ReviewSession session(String teacher, String team, int start, int end, int activeMin) {
        ReviewSession s = new ReviewSession();
        s.setId(nextId++);
        s.setTeacherUserId(teacher);
        s.setTeamId(team);
        s.setPage(ReviewSession.TEAM_RESULTS);
        s.setStartedAt(T0.plusSeconds(60L * start));
        s.setLastActivityAt(T0.plusSeconds(60L * end));
        s.setLastHeartbeatAt(T0.plusSeconds(60L * end));
        s.setActiveMs(60_000L * activeMin);
        s.end(T0.plusSeconds(60L * end), ReviewSession.LEFT);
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

        // 3 of 6 goal-stage pairs covered = 50 %, though only G1 is complete in both stages.
        assertEquals(50.0, coverage.pct());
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
        return gap(goalId, category, to, "objective:" + goalId);
    }

    private static com.ieee.evaluator.synctrace.model.ContinuityFinding gap(long goalId, String category,
            com.ieee.evaluator.synctrace.model.TraceComponent.DocType to, String components) {
        var finding = new com.ieee.evaluator.synctrace.model.ContinuityFinding();
        finding.setGoalId(goalId);
        finding.setCategory(category);
        finding.setDocTypeTo(to);
        finding.setComponents(components);
        return finding;
    }

    /** A goal with Specific objectives {@code objectiveIds}, every required component in each stage. */
    private static com.ieee.evaluator.synctrace.service.TraceabilityClusterService.GoalCluster withObjectives(
            long goalId, List<Long> objectiveIds, com.ieee.evaluator.synctrace.model.TraceComponent.DocType... mapped) {
        var base = row(goalId, mapped);
        List<com.ieee.evaluator.synctrace.model.SmartGoal> children = objectiveIds.stream().map(id -> {
            var child = new com.ieee.evaluator.synctrace.model.SmartGoal();
            child.setId(id);
            child.setParentGoalId(goalId);
            return child;
        }).toList();
        return new com.ieee.evaluator.synctrace.service.TraceabilityClusterService.GoalCluster(
            base.primary(), children, base.componentsByDocType());
    }

    @Test
    void coverageCountsEachObjectiveInEachStage() {
        var SRS = com.ieee.evaluator.synctrace.model.TraceComponent.DocType.SRS;
        var SDD = com.ieee.evaluator.synctrace.model.TraceComponent.DocType.SDD;
        // One goal, 3 objectives, SRS + SDD reached = 6 pairs.
        var goal = withObjectives(1, List.of(11L, 12L, 13L), SRS, SDD);
        var open = List.of(
            gap(11, "MISSING_REQUIREMENT", SRS, "objective:11:WIREFRAME,UC-01"), // O1 lacks its own wireframe: SRS only
            gap(12, "DOWNSTREAM_OMISSION", SDD, "objective:12,UC-02"),          // O2 isn't designed: SDD only
            gap(1, "UNRELATED_COMPONENT", SDD, "SD-09"));                       // names no objective: not counted
        var coverage = MeasurableTargetsCalculator.GoalCoverage.of(List.of(goal), java.util.EnumSet.of(SRS, SDD), open);
        assertEquals(4, coverage.coveredCells());
        assertEquals(6, coverage.totalCells());
        assertEquals(66.7, coverage.pct());
        assertEquals(1, coverage.partialGoals());

        // An objective with no use case at all can't be carried downstream either.
        var noUseCase = MeasurableTargetsCalculator.GoalCoverage.of(List.of(goal), java.util.EnumSet.of(SRS, SDD),
            List.of(gap(13, "MISSING_REQUIREMENT", SRS, "objective:13")));
        assertEquals(4, noUseCase.coveredCells());

        // A goal missing a required kind covers none of its objectives in that stage.
        var srsOnly = withObjectives(2, List.of(21L, 22L), SRS);
        var missingDesign = MeasurableTargetsCalculator.GoalCoverage.of(List.of(srsOnly), java.util.EnumSet.of(SRS, SDD));
        assertEquals(2, missingDesign.coveredCells());
        assertEquals(4, missingDesign.totalCells());
    }

    @Test
    void aStageCountsOnlyWhenItsComponentsRealizeTheGoal() {
        var SRS = com.ieee.evaluator.synctrace.model.TraceComponent.DocType.SRS;
        var SDD = com.ieee.evaluator.synctrace.model.TraceComponent.DocType.SDD;
        var stages = java.util.EnumSet.of(SRS, SDD);
        var rows = List.of(row(1, SRS, SDD), row(2, SRS, SDD), row(3, SRS, SDD));
        var open = List.of(
            gap(1, "UNRELATED_COMPONENT", SDD, "SD-09"), // G1: names no objective, so it fails status, not coverage
            gap(2, "DOWNSTREAM_OMISSION", SDD),        // G2: no design carries its transaction
            gap(2, "MISSING_COMPONENT", SDD));         // rule gaps are judged by the kinds themselves
        var coverage = MeasurableTargetsCalculator.GoalCoverage.of(rows, stages, open);
        assertEquals(5, coverage.coveredCells(), "G1 SRS + SDD, G2 SRS, G3 SRS + SDD");
        assertEquals(2, coverage.fullyCoveredGoals());
        assertEquals(1, coverage.partialGoals());
        assertEquals(java.util.Map.of("SRS", 3, "SDD", 2),
            MeasurableTargetsCalculator.GoalCoverage.coveredByStage(rows, stages, open));

        // A goal whose AI review didn't finish can't be confirmed in any stage.
        var incomplete = MeasurableTargetsCalculator.GoalCoverage.of(List.of(row(1, SRS)),
            java.util.EnumSet.of(SRS), List.of(gap(1, "REVIEW_INCOMPLETE", SRS)));
        assertEquals(0, incomplete.coveredCells());
        assertEquals(1, incomplete.partialGoals());
    }

    @Test
    void goalCoverageIsCoveredOverTotalCellsAndNullWithoutAMatrix() {
        var SRS = com.ieee.evaluator.synctrace.model.TraceComponent.DocType.SRS;
        var full = MeasurableTargetsCalculator.GoalCoverage.of(List.of(row(1, SRS), row(2, SRS)), java.util.EnumSet.of(SRS));
        assertEquals(100.0, full.pct());
        assertNull(MeasurableTargetsCalculator.GoalCoverage.NONE.pct());
        var withUnmapped = full.plus(MeasurableTargetsCalculator.GoalCoverage.of(List.of(row(3)), java.util.EnumSet.of(SRS)));
        assertEquals(66.7, withUnmapped.pct());
    }

    @Test
    void teamsThatHaveNotStartedAnyStageAreLeftOut() {
        var SRS = com.ieee.evaluator.synctrace.model.TraceComponent.DocType.SRS;
        var notStarted = MeasurableTargetsCalculator.GoalCoverage.of(List.of(row(1), row(2), row(3)),
            java.util.EnumSet.noneOf(com.ieee.evaluator.synctrace.model.TraceComponent.DocType.class));
        assertEquals(MeasurableTargetsCalculator.GoalCoverage.NONE, notStarted);
        assertNull(notStarted.pct());

        // Pooled with a started team, only the started team's goals and cells count.
        var started = MeasurableTargetsCalculator.GoalCoverage.of(List.of(row(4, SRS), row(5)), java.util.EnumSet.of(SRS));
        var pooled = started.plus(notStarted);
        assertEquals(2, pooled.goals());
        assertEquals(1, pooled.unmappedGoals());
        assertEquals(50.0, pooled.pct());
    }

    @Test
    void goalCoverageIsListedSecond() {
        List<TargetSummary> targets = calculator.withGoalCoverage(List.of(
            calculator.runTimes(List.of()), calculator.suggestions(List.of())), List.of(), false);
        assertEquals(List.of("T1", "T2", "T3"), targets.stream().map(TargetSummary::getCode).toList());
    }

    // ── T2 version history ──────────────────────────────────────────────────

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

    // ── T2 after correction: v1 (first Analyze) and v2 (Finish correction) ───

    /** {@code complete} = goals fully covered in every stage started. */
    private static com.ieee.evaluator.synctrace.validation.model.GoalCoverageVersion v1(
            String team, int goals, int complete, String stages) {
        var v = new com.ieee.evaluator.synctrace.validation.model.GoalCoverageVersion();
        v.setTeamId(team);
        v.setVersion(1);
        v.setStatus("INITIAL");
        v.setGoals(goals);
        var byStage = com.ieee.evaluator.synctrace.validation.model.GoalCoverageVersion.parseStages(stages);
        v.setActiveStages(byStage.size());
        v.setCoveredCells(byStage.values().stream().mapToInt(Integer::intValue).sum());
        v.setTotalCells(goals * byStage.size());
        v.setFullyCoveredGoals(complete);
        v.setStageCoverage(stages);
        v.setCreatedAt(T0);
        return v;
    }

    private static com.ieee.evaluator.synctrace.validation.model.GoalCoverageVersion v2(
            String team, int goals, int complete, String stages) {
        return v2(team, goals, complete, -1, stages);
    }

    /** {@code coveredOnV1Stages} = covered goal-stage pairs in the stages v1 had started; -1 = all of v2's. */
    private static com.ieee.evaluator.synctrace.validation.model.GoalCoverageVersion v2(
            String team, int goals, int complete, int coveredOnV1Stages, String stages) {
        var s = new com.ieee.evaluator.synctrace.validation.model.GoalCoverageVersion();
        s.setTeamId(team);
        s.setVersion(2);
        s.setStatus("IMPROVED");
        s.setGoals(goals);
        var byStage = com.ieee.evaluator.synctrace.validation.model.GoalCoverageVersion.parseStages(stages);
        s.setActiveStages(byStage.size());
        s.setCoveredCells(byStage.values().stream().mapToInt(Integer::intValue).sum());
        s.setTotalCells(goals * byStage.size());
        s.setFullyCoveredGoals(complete);
        s.setCoveredCellsOnV1Stages(coveredOnV1Stages < 0 ? s.getCoveredCells() : coveredOnV1Stages);
        s.setStageCoverage(stages);
        s.setCreatedAt(T0.plusSeconds(3600));
        return s;
    }

    private static MeasurableTargetsCalculator.TeamCorrection scored(String team, int coveredOf100) {
        return new MeasurableTargetsCalculator.TeamCorrection(team,
            v1(team, 100, 50, "SRS=50"), v2(team, 100, coveredOf100, "SRS=" + coveredOf100));
    }

    @Test
    void theWorkedExampleComparesV1AndV2OnV1sStages() {
        // 4 goals; v1 has SRS and SDD started, all 4 covered in SRS but only 2 in SDD:
        // 6 of 8 goal-stage pairs = 75 % (only 2 of 4 goals are complete).
        var first = v1("TEAM-A", 4, 2, "SRS=4;SDD=2");
        var corrected = new MeasurableTargetsCalculator.TeamCorrection("TEAM-A", first, v2("TEAM-A", 4, 4, "SRS=4;SDD=4"));
        assertEquals(75.0, corrected.v1Pct());
        assertEquals(1.0, corrected.v2Ratio());
        assertEquals(100.0, corrected.v2OnV1StagesPct());

        // The same team also starts STD in v2 with 2 of 4 covered: 10 of 12 pairs = 83.3 %
        // (only 2 goals are complete in every stage); on v1's stages 8 of 8.
        var withStd = new MeasurableTargetsCalculator.TeamCorrection("TEAM-A", first, v2("TEAM-A", 4, 2, 8, "SRS=4;SDD=4;STD=2"));
        TargetSummary t2 = calculator.goalCoverage(List.of(withStd), false);
        assertEquals(83.3, t2.getValuePct());
        assertEquals(Boolean.FALSE, t2.getTargetMet());
        var row = (java.util.Map<?, ?>) ((List<?>) t2.getDetails().get("teams")).get(0);
        assertEquals(3, row.get("activeStages"));
        assertEquals(2, row.get("fullyCoveredGoals"));
        assertEquals(75.0, row.get("v1Pct"));
        assertEquals(100.0, row.get("v2OnV1StagesPct"), "the v1 → v2 line compares v1's stages only");
    }

    @Test
    void t2IsTheAverageOfScoredTeamsV2Coverage() {
        TargetSummary t2 = calculator.goalCoverage(List.of(
            scored("A", 100), scored("B", 92), scored("C", 85),
            new MeasurableTargetsCalculator.TeamCorrection("D", v1("D", 4, 2, "SRS=2"), null),
            new MeasurableTargetsCalculator.TeamCorrection("E", null, null)), true);

        assertEquals(92.3, t2.getValuePct());
        assertEquals(Boolean.TRUE, t2.getTargetMet());
        assertEquals(3, t2.getCount());
        assertEquals(3, t2.getDetails().get("scoredTeams"));
        assertEquals(1, t2.getDetails().get("pendingTeams"));
        assertEquals(1, t2.getDetails().get("notStartedTeams"));
        assertEquals(2, t2.getDetails().get("teamsMet"), "information only");
        assertEquals("Average v2 coverage of scored teams ≥ 90%; at least 3 teams scored", t2.getDetails().get("passRule"));
        assertNull(t2.getDetails().get("notYetMeasurable"));
    }

    @Test
    void aGoalWithAGapLeftStillCountsTheStagesItCovers() {
        // 4 goals with SRS, SDD and STD started; G4 is missing STD: 11 of 12 pairs = 91.7 %.
        var team = new MeasurableTargetsCalculator.TeamCorrection("TEAM-A", v1("TEAM-A", 4, 0, "SRS=1"),
            v2("TEAM-A", 4, 3, "SRS=4;SDD=4;STD=3"));
        assertEquals(11.0 / 12, team.v2Ratio(), 1e-9);
        assertEquals(Boolean.TRUE, calculator.goalCoverage(List.of(team), false).getTargetMet());

        // A single goal with one stage left out of two is 50 %, not 0 %.
        var single = new MeasurableTargetsCalculator.TeamCorrection("TEAM-B", v1("TEAM-B", 1, 0, "SRS=0"),
            v2("TEAM-B", 1, 0, "SRS=1;SDD=0"));
        assertEquals(50.0, calculator.goalCoverage(List.of(single), false).getValuePct());
    }

    @Test
    void anOlderVersionWithoutTheV1StageCountShowsNoComparison() {
        var older = v2("TEAM-A", 4, 4, "SRS=4");
        older.setCoveredCellsOnV1Stages(null);
        var team = new MeasurableTargetsCalculator.TeamCorrection("TEAM-A", v1("TEAM-A", 4, 2, "SRS=2"), older);
        assertNull(team.v2OnV1StagesPct());
        assertEquals(1.0, team.v2Ratio(), "the score itself doesn't need it");
    }

    @Test
    void anAverageOfTeamPercentagesNotPooledGoals() {
        // A 2-goal team at 100 % and a 10-goal team at 50 %: average 75 %, pooled goals would be 58.3 %.
        var small = new MeasurableTargetsCalculator.TeamCorrection("A", v1("A", 2, 1, "SRS=1"), v2("A", 2, 2, "SRS=2"));
        var large = new MeasurableTargetsCalculator.TeamCorrection("B", v1("B", 10, 1, "SRS=1"), v2("B", 10, 5, "SRS=5"));
        assertEquals(75.0, calculator.goalCoverage(List.of(small, large), false).getValuePct());
    }

    @Test
    void fewerThanThreeScoredTeamsIsNotYetMeasurable() {
        TargetSummary t2 = calculator.goalCoverage(List.of(scored("A", 100), scored("B", 95),
            new MeasurableTargetsCalculator.TeamCorrection("C", v1("C", 4, 2, "SRS=2"), null)), true);
        assertEquals(97.5, t2.getValuePct());
        assertNull(t2.getTargetMet());
        assertEquals(true, t2.getDetails().get("notYetMeasurable"));
        assertEquals(3, t2.getDetails().get("minTeams"));

        // A team's own card has no minimum: its v2 decides.
        assertEquals(Boolean.TRUE, calculator.goalCoverage(List.of(scored("A", 100)), false).getTargetMet());
        // Pending correction: no score.
        TargetSummary pending = calculator.goalCoverage(List.of(
            new MeasurableTargetsCalculator.TeamCorrection("C", v1("C", 4, 2, "SRS=2"), null)), false);
        assertNull(pending.getValuePct());
        assertNull(pending.getTargetMet());
        assertEquals(1, pending.getDetails().get("pendingTeams"));
    }
}
