package com.ieee.evaluator.synctrace.validation.service;

import com.ieee.evaluator.synctrace.model.ContinuityFinding;
import com.ieee.evaluator.synctrace.model.MappingSuggestion;
import com.ieee.evaluator.synctrace.model.TraceComponent.DocType;
import com.ieee.evaluator.synctrace.service.TraceabilityClusterService;
import com.ieee.evaluator.synctrace.service.TraceabilityClusterService.GoalCluster;
import com.ieee.evaluator.synctrace.validation.config.ValidationProperties;
import com.ieee.evaluator.synctrace.validation.model.*;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.function.Predicate;

/**
 * The math behind the seven measurable SMART Goal targets (pure; no database access).
 *
 * <table>
 *   <tr><th>Code</th><th>Target</th><th>Source</th></tr>
 *   <tr><td>T1</td><td>Each retrieval, extraction or preprocessing run ≤ 5 min</td><td>M1 + M2 + M3 events</td></tr>
 *   <tr><td>T2</td><td>SMART Goal coverage ≥ 90 % after user correction</td><td>v1 (first Analyze version) and v2 (Finish correction snapshot)</td></tr>
 *   <tr><td>T3</td><td>≥ 70 % of reviewed AI-suggested links accepted or edited</td><td>mapping_suggestions</td></tr>
 *   <tr><td>T4</td><td>Gap-detection precision ≥ 85 %</td><td>teacher finding reviews</td></tr>
 *   <tr><td>T5</td><td>100 % of gaps have an explanation and a recommendation</td><td>M7 coverage per run</td></tr>
 *   <tr><td>T6</td><td>Average teacher review of a group ≤ 10 min</td><td>review sessions (team's results page)</td></tr>
 *   <tr><td>T7</td><td>Audit report export ≤ 10 s</td><td>M8 events</td></tr>
 * </table>
 *
 * Timed targets: a run is within target only if it succeeded and took at most the limit; Met
 * means at least {@code required-pct-within-target} % of runs were within (100 % by default, as
 * the targets say "each run"). Rate targets: Met when the rate reaches the target. No data → null.
 * T2 reads each team's v1 (its first Analyze version) and v2 (the newest "Finish correction"
 * snapshot), both by the stage coverage rule the Results page uses ({@link GoalCoverage});
 * see {@link TeamCorrection}.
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
            Instant now,
            /** Overview page visits; only the pooled summary has them (they belong to no team). */
            List<OverviewSession> overviewSessions,
            /** All teams pooled: T6 then needs the minimum number of teams with reviews. */
            boolean pooled) {

        /** One team's data: no Overview time, no minimum-teams rule. */
        public Data(List<ValidationEvent> events, List<MappingSuggestion> suggestions,
                List<AnalysisCoverage> analysisCoverage, List<FindingReview> reviews,
                List<ReviewSession> reviewSessions, List<String> currentGapKeys,
                Predicate<Instant> inWindow, Instant now) {
            this(events, suggestions, analysisCoverage, reviews, reviewSessions, currentGapKeys,
                inWindow, now, List.of(), false);
        }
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
            reviewSessions(data.reviewSessions(), data.overviewSessions(), data.pooled(), data.now()),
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

    /**
     * One review: a teacher's sessions on one team's results page, each starting at most the
     * review gap after the previous one ended (going back to the Overview and returning within
     * the gap stays one review). Its time is the sum of the sessions' active time.
     *
     * @param inProgress a session in it is still beating; the review is not counted yet
     */
    public record Review(String teacherId, String teamKey, Instant startedAt, Instant endedAt,
            long activeMs, int sessions, boolean inProgress) {

        Review plus(ReviewSession session, boolean live) {
            Instant end = session.effectiveEnd().isAfter(endedAt) ? session.effectiveEnd() : endedAt;
            return new Review(teacherId, teamKey, startedAt, end, activeMs + activeMs(session),
                sessions + 1, inProgress || live);
        }

        static Review of(ReviewSession session, boolean live) {
            return new Review(session.getTeacherUserId(), ValidationFilter.key(session.getTeamId()),
                session.getStartedAt(), session.effectiveEnd(), activeMs(session), 1, live);
        }

        private static long activeMs(ReviewSession session) {
            return session.getActiveMs() == null ? 0 : session.getActiveMs();
        }
    }

    /** Groups tagged sessions into reviews (untagged ones, recorded before tagging, are left out). */
    public static List<Review> reviews(List<ReviewSession> sessions, Instant now, ValidationProperties.Review settings) {
        Map<String, List<ReviewSession>> byTeacherAndTeam = new TreeMap<>();
        for (ReviewSession session : sessions) {
            if (!session.isTagged()) continue;
            String key = session.getTeacherUserId() + "\u0000" + ValidationFilter.key(session.getTeamId());
            byTeacherAndTeam.computeIfAbsent(key, k -> new ArrayList<>()).add(session);
        }
        List<Review> reviews = new ArrayList<>();
        for (List<ReviewSession> group : byTeacherAndTeam.values()) {
            group.sort(Comparator.comparing(ReviewSession::getStartedAt)
                .thenComparing(ReviewSession::getId, Comparator.nullsLast(Comparator.naturalOrder())));
            Review current = null;
            for (ReviewSession session : group) {
                boolean live = session.isLive(now, settings.staleMs());
                if (current != null
                        && Duration.between(current.endedAt(), session.getStartedAt()).toMillis() <= settings.reviewGapMs()) {
                    current = current.plus(session, live);
                } else {
                    if (current != null) reviews.add(current);
                    current = Review.of(session, live);
                }
            }
            if (current != null) reviews.add(current);
        }
        reviews.sort(Comparator.comparing(Review::startedAt));
        return reviews;
    }

    /**
     * T6 per review: latest, average and longest review time, reviews over the limit. Met when
     * the average review time is within the limit; over-limit reviews and Teams met are shown for
     * information only. Pooled, T6 is "not yet measurable" until enough teams have a review.
     */
    TargetSummary reviewSessions(List<ReviewSession> sessions, List<OverviewSession> overview,
            boolean pooled, Instant now) {
        long limit = properties.targets().reviewMaxMs();
        List<Review> all = reviews(sessions, now, properties.review());
        List<Review> done = all.stream().filter(r -> !r.inProgress()).toList();
        List<Run> runs = done.stream().map(r -> new Run(r.activeMs(), r.startedAt(), true, limit)).toList();

        TargetSummary summary = base(T6, "Teacher review time per group", limit, "ms", "max");
        timed(summary, runs);
        summary.setFailed(null);
        summary.setPctWithinTarget(null);
        summary.setTargetMet(runs.isEmpty() ? null : summary.getAverageMs() <= limit);

        int teams = (int) done.stream().map(Review::teamKey).distinct().count();
        summary.detail("inProgress", all.size() - done.size())
            .detail("sessions", (int) sessions.stream().filter(ReviewSession::isTagged).count())
            .detail("teamsWithReviews", teams)
            // Recorded before sessions were tagged with their page: page unknown, not counted.
            .detail("untaggedExcluded", (int) sessions.stream().filter(s -> !s.isTagged()).count());
        if (!pooled) return summary;

        int minTeams = properties.targets().minScoredTeams();
        summary.detail("minTeams", minTeams);
        if (teams < minTeams) {
            summary.setTargetMet(null);
            summary.detail("notYetMeasurable", true);
        }
        // Overview time is shown here but given to no team.
        List<OverviewSession> visits = overview == null ? List.of() : overview;
        long overviewMs = visits.stream().mapToLong(v -> v.getActiveMs() == null ? 0 : v.getActiveMs()).sum();
        summary.detail("overviewSessions", visits.size())
            .detail("overviewMs", overviewMs)
            .detail("overviewAverageMs", visits.isEmpty() ? null : Math.round((double) overviewMs / visits.size()));
        return summary;
    }

    // ── T2 ──────────────────────────────────────────────────────────────────

    /**
     * SMART goal coverage of one team (or several pooled), counted per transaction: each
     * goal's Specific objectives (or the General goal when it has none) in each stage the team
     * has started. A stage is active once any goal row maps a component to it, matching the
     * Results page. An objective is covered in a stage when the goal has every component that
     * stage needs and no open (not dismissed) analysis gap there names the objective
     * ({@link TraceabilityClusterService#objectivesCovered}). Coverage = covered objective-stage
     * pairs ÷ (objectives × active stages), so a goal with gaps left still earns the
     * transactions it does cover. {@code coveredCells}/{@code totalCells} hold those pair counts.
     * A goal is fully covered when all its objectives are covered in every active stage.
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
            int covered = 0, total = 0, full = 0, partial = 0, unmapped = 0;
            for (GoalCluster cluster : clusters) {
                int objectives = TraceabilityClusterService.objectiveIds(cluster).size();
                int rowCovered = 0;
                for (DocType stage : activeStages) {
                    rowCovered += TraceabilityClusterService.objectivesCovered(cluster, stage, openFindings);
                }
                int rowTotal = objectives * activeStages.size();
                covered += rowCovered;
                total += rowTotal;
                // Unmapped: nothing mapped at all. Components that are incomplete or don't realize the goal are partial.
                boolean mappedAny = activeStages.stream().anyMatch(stage -> !cluster.components(stage).isEmpty());
                if (!mappedAny) unmapped++;
                else if (rowCovered < rowTotal) partial++;
                else full++;
            }
            return new GoalCoverage(clusters.size(), activeStages.size(), covered, total, full, partial, unmapped);
        }

        /** Covered objective-stage pairs ÷ (objectives × active stages), percent; null with no stage started. */
        public Double pct() {
            return totalCells == 0 || goals == 0 ? null : round1(100.0 * coveredCells / totalCells);
        }

        public GoalCoverage plus(GoalCoverage other) {
            return new GoalCoverage(goals + other.goals, Math.max(activeStages, other.activeStages),
                coveredCells + other.coveredCells, totalCells + other.totalCells,
                fullyCoveredGoals + other.fullyCoveredGoals, partialGoals + other.partialGoals,
                unmappedGoals + other.unmappedGoals);
        }

        /** Covered objectives per started stage, in matrix order; what a version's label compares. */
        public static Map<String, Integer> coveredByStage(List<GoalCluster> clusters, Set<DocType> activeStages,
                Collection<ContinuityFinding> openFindings) {
            Map<String, Integer> byStage = new LinkedHashMap<>();
            for (DocType stage : DocType.values()) {
                if (!activeStages.contains(stage)) continue;
                byStage.put(stage.name(), clusters.stream()
                    .mapToInt(c -> TraceabilityClusterService.objectivesCovered(c, stage, openFindings)).sum());
            }
            return byStage;
        }
    }

    /** T2 team states. */
    public static final String SCORED = "SCORED", PENDING_CORRECTION = "PENDING_CORRECTION", NOT_STARTED = "NOT_STARTED";

    /**
     * One team's T2 state: {@code v1} is its first Analyze version (before correction), {@code v2}
     * its newest Analyze version whose links differ from v1's (after correction). Scored = has a
     * v2; pending correction = v1 but no v2; not started = no v1.
     */
    public record TeamCorrection(String teamId, GoalCoverageVersion v1, GoalCoverageVersion v2) {

        public String state() {
            if (v2 != null) return SCORED;
            return v1 != null ? PENDING_CORRECTION : NOT_STARTED;
        }

        /**
         * v2 coverage: covered objective-stage pairs ÷ (objectives × stages started in v2), unrounded; null
         * without a v2.
         */
        public Double v2Ratio() {
            return v2 == null || v2.getTotalCells() == 0 || v2.getGoals() == 0 ? null
                : (double) v2.getCoveredCells() / v2.getTotalCells();
        }

        /** v1 coverage: covered objective-stage pairs ÷ (objectives × stages started in v1), percent. */
        public Double v1Pct() {
            return v1 == null || v1.getTotalCells() == 0 || v1.getGoals() == 0 ? null
                : round1(100.0 * v1.getCoveredCells() / v1.getTotalCells());
        }

        /**
         * v2 coverage counted on v1's stages only, so the v1 → v2 change is like for like: v2's
         * covered objective-stage pairs in v1's stages ÷ (v2's objectives × v1's stages). v2's
         * objective count is its total pairs ÷ its stages. Null for versions saved before this
         * count was stored.
         */
        public Double v2OnV1StagesPct() {
            if (v1 == null || v2 == null || v2.getCoveredCellsOnV1Stages() == null || v2.getActiveStages() == 0) return null;
            int total = v2.getTotalCells() / v2.getActiveStages() * v1.getActiveStages();
            return total == 0 ? null : round1(100.0 * v2.getCoveredCellsOnV1Stages() / total);
        }
    }

    /** "Average v2 coverage of scored teams ≥ 90%; at least 3 teams scored", from the settings. */
    String goalCoveragePassRule() {
        return "Average v2 coverage of scored teams ≥ " + formatNumber(properties.targets().goalCoverageMinPct())
            + "%; at least " + properties.targets().minScoredTeams() + " teams scored";
    }

    /**
     * T2: the average of the scored teams' v2 coverage percentages (not pooled cells). Met when
     * the average reaches the target. Pooled, "not yet measurable" until enough teams are scored.
     * Teams met (v2 ≥ target) is information only.
     */
    TargetSummary goalCoverage(List<TeamCorrection> teams, boolean pooled) {
        double min = properties.targets().goalCoverageMinPct();
        TargetSummary summary = base(T2, "SMART Goal coverage after correction", min, "%", "min");
        List<TeamCorrection> scored = teams.stream().filter(t -> SCORED.equals(t.state())).toList();
        summary.setCount(scored.size());
        Double average = scored.isEmpty() ? null
            : round1(100.0 * scored.stream().mapToDouble(TeamCorrection::v2Ratio).average().orElse(0));
        summary.setValuePct(average);
        summary.setTargetMet(average == null ? null : average >= min);

        int minTeams = properties.targets().minScoredTeams();
        summary.detail("passRule", goalCoveragePassRule())
            .detail("scoredTeams", scored.size())
            .detail("pendingTeams", (int) teams.stream().filter(t -> PENDING_CORRECTION.equals(t.state())).count())
            .detail("notStartedTeams", (int) teams.stream().filter(t -> NOT_STARTED.equals(t.state())).count())
            .detail("teamsMet", (int) scored.stream().filter(t -> 100.0 * t.v2Ratio() >= min).count());
        if (pooled) {
            summary.detail("minTeams", minTeams);
            if (scored.size() < minTeams) {
                summary.setTargetMet(null);
                summary.detail("notYetMeasurable", true);
            }
        }
        summary.detail("teams", scored.stream()
            .sorted(Comparator.comparing(TeamCorrection::teamId, String.CASE_INSENSITIVE_ORDER))
            .map(t -> {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("teamId", t.teamId());
                row.put("pct", round1(100.0 * t.v2Ratio()));
                row.put("activeStages", t.v2().getActiveStages());
                row.put("goals", t.v2().getGoals());
                row.put("fullyCoveredGoals", t.v2().getFullyCoveredGoals());
                row.put("v1Pct", t.v1Pct());
                row.put("v2OnV1StagesPct", t.v2OnV1StagesPct());
                row.put("version", t.v2().getVersion());
                row.put("createdAt", t.v2().getCreatedAt());
                return row;
            }).toList());
        return summary;
    }

    private static String formatNumber(double value) {
        return value == Math.rint(value) ? String.valueOf((long) value) : String.valueOf(value);
    }

    /** The other targets with T2 placed second, so every list reads T1, T2, T3 … T7. */
    public List<TargetSummary> withGoalCoverage(List<TargetSummary> targets, List<TeamCorrection> teams, boolean pooled) {
        List<TargetSummary> all = new ArrayList<>(targets);
        all.add(Math.min(1, all.size()), goalCoverage(teams, pooled));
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
