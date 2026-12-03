package com.ieee.evaluator.synctrace.validation.service;

import com.ieee.evaluator.synctrace.model.ContinuityFinding;
import com.ieee.evaluator.synctrace.model.MappingSuggestion;
import com.ieee.evaluator.synctrace.model.TraceComponent.DocType;
import com.ieee.evaluator.synctrace.service.TraceabilityClusterService;
import com.ieee.evaluator.synctrace.service.TraceabilityClusterService.GoalCluster;
import com.ieee.evaluator.synctrace.validation.config.ValidationProperties;
import com.ieee.evaluator.synctrace.validation.model.*;

import java.time.Instant;
import java.util.*;
import java.util.function.Predicate;

/**
 * The math behind the seven measurable SMART Goal targets (pure; no database access).
 *
 * <table>
 *   <tr><th>Code</th><th>Target</th><th>Source</th></tr>
 *   <tr><td>T1</td><td>Each retrieval, extraction or preprocessing run ≤ 5 min</td><td>M1 + M2 + M3 events</td></tr>
 *   <tr><td>T2</td><td>SMART Goal coverage ≥ 90 % after user correction</td><td>coverage versions (one per Analyze run)</td></tr>
 *   <tr><td>T3</td><td>≥ 70 % of reviewed AI-suggested links accepted or edited</td><td>mapping_suggestions</td></tr>
 *   <tr><td>T4</td><td>Gap-detection precision ≥ 85 %</td><td>teacher finding reviews</td></tr>
 *   <tr><td>T5</td><td>100 % of gaps have an explanation and a recommendation</td><td>M7 coverage per run</td></tr>
 *   <tr><td>T6</td><td>Teacher monitoring and review of a group ≤ 10 min</td><td>review sessions</td></tr>
 *   <tr><td>T7</td><td>Audit report export ≤ 10 s</td><td>M8 events</td></tr>
 * </table>
 *
 * Timed targets: a run is within target only if it succeeded and took at most the limit; Met
 * means at least {@code required-pct-within-target} % of runs were within (100 % by default, as
 * the targets say "each run"). Rate targets: Met when the rate reaches the target. No data → null.
 * T2 reads the team's coverage versions: a snapshot of the saved matrix after every team-wide
 * Analyze run, by the stage coverage rule the Results page uses ({@link GoalCoverage}). Only
 * teams with a correction (v2 or later) are measured; see {@link CoverageHistory}.
 */
public final class MeasurableTargetsCalculator {

    public static final String T1 = "T1", T2 = "T2", T3 = "T3", T4 = "T4", T5 = "T5", T6 = "T6", T7 = "T7";

    /** Everything one summary needs, already filtered to the teams in scope. */
    public record Data(
            List<ValidationEvent> events,
            List<MappingSuggestion> suggestions,
            List<AnalysisCoverage> analysisCoverage,
            List<FindingReview> reviews,
            List<ReviewSession> reviewSessions,
            List<String> currentGapKeys,
            Predicate<Instant> inWindow,
            Instant now) {
    }

    private final ValidationProperties properties;

    public MeasurableTargetsCalculator(ValidationProperties properties) {
        this.properties = properties;
    }

    public List<TargetSummary> summarize(Data data) {
        return List.of(
            runTimes(data.events()),
            suggestions(data.suggestions()),
            precision(data.reviews(), data.currentGapKeys(), data.inWindow()),
            diagnosisCoverage(data.analysisCoverage()),
            reviewSessions(data.reviewSessions(), data.now()),
            exports(data.events()));
    }

    // ── T1 ──────────────────────────────────────────────────────────────────

    private static final Map<String, String> T1_PARTS = new LinkedHashMap<>();
    static {
        T1_PARTS.put("M1", "SMART Goal extraction");
        T1_PARTS.put("M2", "Component extraction (per document)");
        T1_PARTS.put("M3", "Repository ingestion (per repository)");
    }

    TargetSummary runTimes(List<ValidationEvent> events) {
        ValidationProperties.Targets targets = properties.targets();
        List<Run> all = new ArrayList<>();
        TargetSummary summary = base(T1, "Retrieval, extraction and preprocessing run time", targets.m1MaxMs(), "ms", "max");
        for (Map.Entry<String, String> part : T1_PARTS.entrySet()) {
            long limit = targets.maxMsFor(MetricCode.valueOf(part.getKey()));
            List<Run> runs = events.stream()
                .filter(e -> part.getKey().equals(e.getMetricCode()))
                .map(e -> Run.of(e, limit)).toList();
            all.addAll(runs);
            TargetSummary row = base(part.getKey(), part.getValue(), limit, "ms", "max");
            timed(row, runs);
            summary.addBreakdown(row);
        }
        return timed(summary, all);
    }

    // ── T7 ──────────────────────────────────────────────────────────────────

    TargetSummary exports(List<ValidationEvent> events) {
        long limit = properties.targets().m8MaxMs();
        List<ValidationEvent> exports = events.stream().filter(e -> "M8".equals(e.getMetricCode())).toList();
        TargetSummary summary = base(T7, "Audit report export time", limit, "ms", "max");
        Map<String, List<Run>> byFormat = new TreeMap<>();
        for (ValidationEvent event : exports) {
            String format = event.getExportFormat() == null ? "other" : event.getExportFormat().toUpperCase(Locale.ROOT);
            byFormat.computeIfAbsent(format, k -> new ArrayList<>()).add(Run.of(event, limit));
        }
        byFormat.forEach((format, runs) -> summary.addBreakdown(timed(base(format, format + " export", limit, "ms", "max"), runs)));
        return timed(summary, exports.stream().map(e -> Run.of(e, limit)).toList());
    }

    // ── T6 ──────────────────────────────────────────────────────────────────

    TargetSummary reviewSessions(List<ReviewSession> sessions, Instant now) {
        long limit = properties.targets().reviewMaxMs();
        List<Run> runs = new ArrayList<>();
        int inProgress = 0;
        for (ReviewSession session : sessions) {
            Long duration = ReviewSessionService.effectiveDurationMs(session, now, properties.review());
            if (duration == null) {
                inProgress++;
                continue;
            }
            runs.add(new Run(duration, session.getStartedAt(), true, limit));
        }
        TargetSummary summary = base(T6, "Teacher monitoring and review of a group", limit, "ms", "max");
        timed(summary, runs);
        summary.setFailed(null);
        return summary.detail("inProgress", inProgress);
    }

    // ── T2 ──────────────────────────────────────────────────────────────────

    /**
     * Matrix cells of one team (or several pooled). Only the stages the team has started count:
     * a stage (document column) is active once any goal row maps a component to it, matching
     * the coverage shown on the Results page. A cell is covered only when the goal has every
     * component that stage needs and those components realize the goal: no open (not dismissed)
     * analysis gap in that stage ({@link TraceabilityClusterService#stageCovered}). So a goal is
     * fully covered only when all its necessary components are mapped and realize it.
     * Coverage = covered cells ÷ (goal rows × active stages).
     */
    public record GoalCoverage(int goals, int activeStages, int coveredCells, int totalCells,
            int fullyCoveredGoals, int partialGoals, int unmappedGoals) {

        public static final GoalCoverage NONE = new GoalCoverage(0, 0, 0, 0, 0, 0, 0);

        public static GoalCoverage of(List<GoalCluster> clusters, Set<DocType> activeStages) {
            return of(clusters, activeStages, List.of());
        }

        /** @param openFindings the team's current findings without dismissed ones; see {@link TraceabilityClusterService#stageCovered} */
        public static GoalCoverage of(List<GoalCluster> clusters, Set<DocType> activeStages,
                Collection<ContinuityFinding> openFindings) {
            // A team that hasn't started any stage has nothing to measure yet: it is left out
            // entirely (No data), and its goals don't count as unmapped in a pooled total.
            if (activeStages.isEmpty()) return NONE;
            int covered = 0, full = 0, partial = 0, unmapped = 0;
            for (GoalCluster cluster : clusters) {
                Set<DocType> unrealized = TraceabilityClusterService.unrealizedStages(cluster, openFindings);
                int rowCovered = (int) activeStages.stream()
                    .filter(stage -> TraceabilityClusterService.stageCovered(cluster, stage, unrealized)).count();
                covered += rowCovered;
                // Unmapped: nothing mapped at all. Components that are incomplete or don't realize the goal are partial.
                boolean mappedAny = activeStages.stream().anyMatch(stage -> !cluster.components(stage).isEmpty());
                if (!mappedAny) unmapped++;
                else if (rowCovered < activeStages.size()) partial++;
                else full++;
            }
            return new GoalCoverage(clusters.size(), activeStages.size(), covered,
                clusters.size() * activeStages.size(), full, partial, unmapped);
        }

        public GoalCoverage plus(GoalCoverage other) {
            return new GoalCoverage(goals + other.goals, Math.max(activeStages, other.activeStages),
                coveredCells + other.coveredCells, totalCells + other.totalCells,
                fullyCoveredGoals + other.fullyCoveredGoals, partialGoals + other.partialGoals,
                unmappedGoals + other.unmappedGoals);
        }

        /** Covered goals per started stage, in matrix order; what a version's label compares. */
        public static Map<String, Integer> coveredByStage(List<GoalCluster> clusters, Set<DocType> activeStages,
                Collection<ContinuityFinding> openFindings) {
            Map<GoalCluster, Set<DocType>> unrealized = new HashMap<>();
            clusters.forEach(c -> unrealized.put(c, TraceabilityClusterService.unrealizedStages(c, openFindings)));
            Map<String, Integer> byStage = new LinkedHashMap<>();
            for (DocType stage : DocType.values()) {
                if (!activeStages.contains(stage)) continue;
                byStage.put(stage.name(), (int) clusters.stream()
                    .filter(c -> TraceabilityClusterService.stageCovered(c, stage, unrealized.get(c))).count());
            }
            return byStage;
        }
    }

    /**
     * T2 from a team's coverage versions (one per Analyze run). A team gets a score only once it
     * has updated its mapping since v1 <em>and</em> run Analyze on that mapping:
     * <ul>
     *   <li><b>scored</b> ({@code correctedTeams}): a later version's mapping differs from v1's,
     *       and the mapping hasn't changed since the newest version. Its newest version is the
     *       value; v1 and {@code latestOnInitialStages} (the newest version over v1's stages only)
     *       give a like-for-like before → after.</li>
     *   <li><b>awaiting analysis</b>: the mapping changed after the newest version, so that version
     *       no longer shows it. No score until the next Analyze run.</li>
     *   <li><b>not updated</b>: only v1, or later runs with the same links as v1.</li>
     * </ul>
     * Only scored teams add cells, so the pooled total is made of scored teams alone. Versions
     * saved before the mapping fingerprint existed count as updated and current.
     */
    public record CoverageHistory(GoalCoverage initial, GoalCoverage latest, GoalCoverage latestOnInitialStages,
            int versions, String latestStatus, int teams, int correctedTeams, int awaitingAnalysisTeams,
            List<GoalCoverageVersion> history) {

        public static final CoverageHistory NONE = new CoverageHistory(
            GoalCoverage.NONE, GoalCoverage.NONE, GoalCoverage.NONE, 0, null, 0, 0, 0, List.of());

        /** One team's versions, oldest first, without checking the current mapping. */
        public static CoverageHistory of(List<GoalCoverageVersion> versions) {
            return of(versions, null);
        }

        /**
         * @param currentMappingHash the hash of the team's links now ({@link GoalCoverageHistoryService#currentMappingHash});
         *                           null skips the "changed since the last analysis" check
         */
        public static CoverageHistory of(List<GoalCoverageVersion> versions, String currentMappingHash) {
            if (versions == null || versions.isEmpty()) return NONE;
            GoalCoverageVersion first = versions.get(0);
            GoalCoverageVersion last = versions.get(versions.size() - 1);
            boolean stale = currentMappingHash != null && last.getMappingHash() != null
                && !currentMappingHash.equals(last.getMappingHash());
            boolean scored = !stale && corrected(versions);
            return new CoverageHistory(
                scored ? first.coverage() : GoalCoverage.NONE,
                scored ? last.coverage() : GoalCoverage.NONE,
                scored ? onStagesOf(first, last) : GoalCoverage.NONE,
                versions.size(), last.getStatus(), 1, scored ? 1 : 0, stale ? 1 : 0, List.copyOf(versions));
        }

        private static boolean corrected(List<GoalCoverageVersion> versions) {
            String initialHash = versions.get(0).getMappingHash();
            for (GoalCoverageVersion later : versions.subList(1, versions.size())) {
                if (initialHash == null || later.getMappingHash() == null) return true;
                if (!initialHash.equals(later.getMappingHash())) return true;
            }
            return false;
        }

        /** {@code later}'s covered cells in {@code first}'s stages only. */
        private static GoalCoverage onStagesOf(GoalCoverageVersion first, GoalCoverageVersion later) {
            Map<String, Integer> laterByStage = later.stageCoverageMap();
            Set<String> stages = first.stageCoverageMap().keySet();
            int covered = stages.stream().mapToInt(stage -> laterByStage.getOrDefault(stage, 0)).sum();
            return new GoalCoverage(later.getGoals(), stages.size(), covered,
                later.getGoals() * stages.size(), 0, 0, 0);
        }

        /** Teams with no mapping update since v1 (and none waiting for an analysis). */
        public int uncorrectedTeams() {
            return teams - correctedTeams - awaitingAnalysisTeams;
        }

        /** Pools teams: cells add up; the per-team history and status are not carried. */
        public CoverageHistory plus(CoverageHistory other) {
            return new CoverageHistory(initial.plus(other.initial), latest.plus(other.latest),
                latestOnInitialStages.plus(other.latestOnInitialStages), versions + other.versions, null,
                teams + other.teams, correctedTeams + other.correctedTeams,
                awaitingAnalysisTeams + other.awaitingAnalysisTeams, List.of());
        }
    }

    TargetSummary goalCoverage(GoalCoverage coverage) {
        double min = properties.targets().goalCoverageMinPct();
        TargetSummary summary = base(T2, "SMART Goal coverage", min, "%", "min");
        summary.setCount(coverage.goals());
        Double pct = pct(coverage);
        summary.setValuePct(pct);
        summary.setTargetMet(pct == null ? null : pct >= min);
        return summary.detail("coveredCells", coverage.coveredCells()).detail("totalCells", coverage.totalCells())
            .detail("activeStages", coverage.activeStages()).detail("fullyCoveredGoals", coverage.fullyCoveredGoals())
            .detail("partialGoals", coverage.partialGoals()).detail("unmappedGoals", coverage.unmappedGoals());
    }

    /** T2 after user correction: the latest version, with v1 alongside it and the version list. */
    TargetSummary goalCoverage(CoverageHistory history) {
        TargetSummary summary = goalCoverage(history.latest());
        summary.detail("versions", history.versions())
            .detail("initialPct", pct(history.initial()))
            .detail("latestOnInitialStagesPct", pct(history.latestOnInitialStages()))
            .detail("latestStatus", history.latestStatus())
            .detail("teams", history.teams())
            .detail("correctedTeams", history.correctedTeams())
            .detail("uncorrectedTeams", history.uncorrectedTeams())
            .detail("awaitingAnalysisTeams", history.awaitingAnalysisTeams());
        if (!history.history().isEmpty()) {
            summary.detail("history", history.history().stream().map(v -> {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("version", v.getVersion());
                row.put("status", v.getStatus());
                row.put("pct", v.coveragePct());
                row.put("goals", v.getGoals());
                row.put("fullyCoveredGoals", v.getFullyCoveredGoals());
                row.put("coveredCells", v.getCoveredCells());
                row.put("totalCells", v.getTotalCells());
                row.put("activeStages", v.getActiveStages());
                row.put("createdAt", v.getCreatedAt());
                return row;
            }).toList());
        }
        return summary;
    }

    private static Double pct(GoalCoverage coverage) {
        return coverage.totalCells() == 0 ? null : round1(100.0 * coverage.coveredCells() / coverage.totalCells());
    }

    /** The other targets with T2 placed second, so every list reads T1, T2, T3 … T7. */
    public List<TargetSummary> withGoalCoverage(List<TargetSummary> targets, CoverageHistory coverage) {
        List<TargetSummary> all = new ArrayList<>(targets);
        all.add(Math.min(1, all.size()), goalCoverage(coverage));
        return all;
    }

    // ── T3 ──────────────────────────────────────────────────────────────────

    /** Same rule as M5: (accepted + edited) ÷ (accepted + edited + rejected by a user). */
    TargetSummary suggestions(List<MappingSuggestion> suggestions) {
        int accepted = 0, edited = 0, rejected = 0, pending = 0;
        for (MappingSuggestion s : suggestions) {
            switch (s.getStatus()) {
                case ACCEPTED -> accepted++;
                case EDITED -> edited++;
                case REJECTED -> {
                    if (!s.isSystemRejected()) rejected++;
                }
                case PENDING -> pending++;
            }
        }
        double min = properties.targets().m5MinRate();
        TargetSummary summary = base(T3, "Reviewed AI-suggested links accepted or edited", min, "%", "min");
        int decided = accepted + edited + rejected;
        summary.setCount(decided);
        Double rate = decided == 0 ? null : round1(100.0 * (accepted + edited) / decided);
        summary.setValuePct(rate);
        summary.setTargetMet(rate == null ? null : rate >= min);
        return summary.detail("accepted", accepted).detail("edited", edited)
            .detail("rejected", rejected).detail("pending", pending);
    }

    // ── T4 ──────────────────────────────────────────────────────────────────

    TargetSummary precision(List<FindingReview> reviews, List<String> currentGapKeys, Predicate<Instant> inWindow) {
        PrecisionCalculator.Counts counts = PrecisionCalculator.compute(reviews, currentGapKeys, inWindow);
        double min = properties.targets().precisionMinPct();
        TargetSummary summary = base(T4, "Gap-detection precision", min, "%", "min");
        summary.setCount(counts.reviewed());
        summary.setValuePct(counts.precisionPct());
        summary.setTargetMet(counts.precisionPct() == null ? null : counts.precisionPct() >= min);
        return summary.detail("confirmed", counts.confirmed()).detail("dismissed", counts.dismissed())
            .detail("unreviewed", counts.unreviewed());
    }

    // ── T5 ──────────────────────────────────────────────────────────────────

    /**
     * Diagnosis coverage per run = gaps with both an explanation and a recommendation ÷ all
     * (non-provisional) gaps in that run. The value pools every run that detected a gap; the
     * latest run's coverage is shown next to it.
     */
    TargetSummary diagnosisCoverage(List<AnalysisCoverage> runs) {
        int counted = 0, both = 0, runsWithGaps = 0;
        AnalysisCoverage latest = null;
        for (AnalysisCoverage run : runs) {
            if (run.countedGaps() == 0) continue; // nothing to explain
            counted += run.countedGaps();
            both += run.getGapsWithBoth();
            runsWithGaps++;
            if (latest == null || !run.getCreatedAt().isBefore(latest.getCreatedAt())) latest = run;
        }
        double min = properties.targets().m7MinCoverage();
        TargetSummary summary = base(T5, "Detected gaps with a diagnostic explanation and a recommendation", min, "%", "min");
        summary.setCount(runsWithGaps);
        Double pct = counted == 0 ? null : round1(100.0 * both / counted);
        summary.setValuePct(pct);
        summary.setTargetMet(pct == null ? null : pct >= min);
        summary.detail("gapsWithBoth", both).detail("gapsDetected", counted)
            .detail("latestRunPct", latest == null ? null : diagnosisCoverage(latest));
        return summary;
    }

    /** Coverage of one run, or null when it detected no gaps. */
    public static Double diagnosisCoverage(AnalysisCoverage run) {
        int counted = run.countedGaps();
        return counted == 0 ? null : round1(100.0 * run.getGapsWithBoth() / counted);
    }

    // ── Shared ──────────────────────────────────────────────────────────────

    record Run(long durationMs, Instant startedAt, boolean succeeded, long limitMs) {
        static Run of(ValidationEvent event, long limitMs) {
            return new Run(event.getDurationMs(), event.getStartedAt(), ValidationEvent.SUCCESS.equals(event.getStatus()), limitMs);
        }

        boolean within() {
            return succeeded && durationMs <= limitMs;
        }
    }

    /** Fills count, latest, average, max, over-limit, failed and Met from a list of runs. */
    TargetSummary timed(TargetSummary summary, List<Run> runs) {
        summary.setCount(runs.size());
        summary.setOverLimit((int) runs.stream().filter(r -> r.durationMs() > r.limitMs()).count());
        summary.setFailed((int) runs.stream().filter(r -> !r.succeeded()).count());
        if (runs.isEmpty()) return summary;
        summary.setLatestMs(runs.stream().max(Comparator.comparing(Run::startedAt)).orElseThrow().durationMs());
        summary.setAverageMs(Math.round(runs.stream().mapToLong(Run::durationMs).average().orElse(0)));
        summary.setMaxMs(runs.stream().mapToLong(Run::durationMs).max().orElse(0));
        double pct = round1(100.0 * runs.stream().filter(Run::within).count() / runs.size());
        summary.setPctWithinTarget(pct);
        summary.setTargetMet(pct >= properties.targets().requiredPctWithinTarget());
        return summary;
    }

    private static TargetSummary base(String code, String label, double target, String unit, String direction) {
        TargetSummary summary = new TargetSummary();
        summary.setCode(code);
        summary.setLabel(label);
        summary.setTarget(target);
        summary.setTargetUnit(unit);
        summary.setDirection(direction);
        return summary;
    }

    static double round1(double value) {
        return Math.round(value * 10.0) / 10.0;
    }
}
