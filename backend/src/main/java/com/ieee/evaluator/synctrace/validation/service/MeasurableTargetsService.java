package com.ieee.evaluator.synctrace.validation.service;

import com.ieee.evaluator.synctrace.model.ContinuityFinding;
import com.ieee.evaluator.synctrace.model.MappingSuggestion;
import com.ieee.evaluator.synctrace.repository.ContinuityFindingRepository;
import com.ieee.evaluator.synctrace.repository.MappingSuggestionRepository;
import com.ieee.evaluator.synctrace.validation.service.MeasurableTargetsCalculator.TeamCorrection;
import org.springframework.beans.factory.annotation.Autowired;
import com.ieee.evaluator.synctrace.validation.config.ValidationProperties;
import com.ieee.evaluator.synctrace.validation.model.*;
import com.ieee.evaluator.synctrace.validation.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Loads what the seven measurable targets (T1–T7, REQ-408) need and computes them per team and
 * for all teams pooled. The Metrics page, the metric exports and the audit report all read the
 * targets through here, so they agree.
 */
@Service
public class MeasurableTargetsService {

    /** The team id of the all-teams pooled row. */
    public static final String OVERALL_ID = "All teams";

    public record Result(List<TeamTargets> teams, TeamTargets overall) {}

    private final ValidationEventRepository eventRepository;
    private final MappingSuggestionRepository suggestionRepository;
    private final AnalysisCoverageRepository analysisCoverageRepository;
    private final FindingReviewRepository reviewRepository;
    private final ReviewSessionRepository reviewSessionRepository;
    private final ContinuityFindingRepository findingRepository;
    private final MeasurableTargetsCalculator calculator;
    private final ZoneId serverZone;
    private final Clock clock;

    public MeasurableTargetsService(ValidationEventRepository eventRepository,
            MappingSuggestionRepository suggestionRepository,
            AnalysisCoverageRepository analysisCoverageRepository,
            FindingReviewRepository reviewRepository,
            ReviewSessionRepository reviewSessionRepository,
            ContinuityFindingRepository findingRepository,
            ValidationProperties properties) {
        this.eventRepository = eventRepository;
        this.suggestionRepository = suggestionRepository;
        this.analysisCoverageRepository = analysisCoverageRepository;
        this.reviewRepository = reviewRepository;
        this.reviewSessionRepository = reviewSessionRepository;
        this.findingRepository = findingRepository;
        this.calculator = new MeasurableTargetsCalculator(properties);
        this.serverZone = ZoneId.systemDefault();
        this.clock = Clock.systemUTC();
    }

    private GoalCoverageHistoryService coverageHistoryService;
    private OverviewSessionRepository overviewSessionRepository;

    /** T6 shows Overview time; without the repository (unit tests) it shows none. */
    @Autowired(required = false)
    void setOverviewSessionRepository(OverviewSessionRepository overviewSessionRepository) {
        this.overviewSessionRepository = overviewSessionRepository;
    }

    /** T2 reads v1 and v2; without them (unit tests) every team is "not started". */
    @Autowired(required = false)
    void setGoalCoverageHistoryService(GoalCoverageHistoryService coverageHistoryService) {
        this.coverageHistoryService = coverageHistoryService;
    }

    /** T2 for one team: its v1 and v2, all time. */
    TeamCorrection correction(String teamId) {
        if (coverageHistoryService == null || teamId == null || teamId.isBlank()) return new TeamCorrection(teamId, null, null);
        return coverageHistoryService.correction(teamId);
    }

    /** Every raw record a summary or export of the measurable targets reads. */
    public record Dataset(
            List<ValidationEvent> events,
            List<MappingSuggestion> suggestions,
            List<AnalysisCoverage> analysisCoverage,
            List<FindingReview> reviews,
            List<ReviewSession> reviewSessions,
            List<ContinuityFinding> currentFindings,
            /** Overview page visits in the window; they belong to no team, so no team filter applies. */
            List<OverviewSession> overviewSessions) {}

    /** Every T2 coverage version of the teams in the filter, oldest first (all time, like T2). */
    @Transactional(readOnly = true)
    public List<GoalCoverageVersion> coverageVersions(Result result) {
        if (coverageHistoryService == null) return List.of();
        List<GoalCoverageVersion> versions = new ArrayList<>();
        result.teams().forEach(team -> versions.addAll(coverageHistoryService.history(team.teamId())));
        return versions;
    }

    /** Every team in the filter (or every team with data), plus all of them pooled. */
    @Transactional(readOnly = true)
    public Result summarize(ValidationFilter filter) {
        return summarize(filter, load(filter));
    }

    @Transactional(readOnly = true)
    public Dataset load(ValidationFilter filter) {
        LocalDateTime localFrom = LocalDateTime.ofInstant(filter.from(), serverZone);
        LocalDateTime localTo = LocalDateTime.ofInstant(filter.to(), serverZone);
        return new Dataset(
            eventRepository.findByStartedAtGreaterThanEqualAndStartedAtLessThanOrderByStartedAtAscIdAsc(filter.from(), filter.to())
                .stream().filter(e -> filter.includesTeam(e.getTeamId())).toList(),
            suggestionRepository.findByCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByCreatedAtAscIdAsc(localFrom, localTo)
                .stream().filter(s -> filter.includesTeam(s.getTeamCode())).toList(),
            analysisCoverageRepository.findByCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByCreatedAtAscIdAsc(filter.from(), filter.to())
                .stream().filter(c -> filter.includesTeam(c.getTeamId())).toList(),
            // Decisions are loaded for all time: the window applies to when the deciding teacher
            // decision was made, and undo/supersede history decides which decision is current.
            reviewRepository.findAllByOrderByDecidedAtAscIdAsc()
                .stream().filter(r -> filter.includesTeam(r.getTeamId())).toList(),
            reviewSessionRepository.findByStartedAtGreaterThanEqualAndStartedAtLessThanOrderByStartedAtAscIdAsc(filter.from(), filter.to())
                .stream().filter(s -> filter.includesTeam(s.getTeamId())).toList(),
            findingRepository.findAll()
                .stream().filter(f -> f.getTeamCode() != null && filter.includesTeam(f.getTeamCode())).toList(),
            overviewSessionRepository == null ? List.of()
                : overviewSessionRepository.findByStartedAtGreaterThanEqualAndStartedAtLessThanOrderByStartedAtAscIdAsc(filter.from(), filter.to()));
    }

    public Result summarize(ValidationFilter filter, Dataset data) {
        List<ValidationEvent> events = data.events();
        List<MappingSuggestion> suggestions = data.suggestions();
        List<AnalysisCoverage> analysisCoverage = data.analysisCoverage();
        List<FindingReview> reviews = data.reviews();
        List<ReviewSession> sessions = data.reviewSessions();
        List<ContinuityFinding> findings = data.currentFindings();

        Map<String, String> names = new TreeMap<>();
        if (!filter.allTeams()) {
            filter.teamIds().forEach(team -> names.putIfAbsent(ValidationFilter.key(team), team.trim()));
        } else {
            events.forEach(e -> addTeam(names, e.getTeamId()));
            suggestions.forEach(s -> addTeam(names, s.getTeamCode()));
            analysisCoverage.forEach(c -> addTeam(names, c.getTeamId()));
            reviews.stream().filter(r -> filter.includesInstant(r.getDecidedAt())).forEach(r -> addTeam(names, r.getTeamId()));
            sessions.stream().filter(ReviewSession::isTagged).forEach(s -> addTeam(names, s.getTeamId()));
            // T2 is all time: a team with a v1 or v2 has data even with nothing else in the window.
            if (coverageHistoryService != null) coverageHistoryService.teamsWithVersions().forEach(t -> addTeam(names, t));
        }

        Instant now = clock.instant();
        var byTeamEvents = groupByTeam(events, ValidationEvent::getTeamId);
        var byTeamSuggestions = groupByTeam(suggestions, MappingSuggestion::getTeamCode);
        var byTeamAnalysis = groupByTeam(analysisCoverage, AnalysisCoverage::getTeamId);
        var byTeamReviews = groupByTeam(reviews, FindingReview::getTeamId);
        var byTeamSessions = groupByTeam(sessions, ReviewSession::getTeamId);
        var byTeamFindings = groupByTeam(findings, ContinuityFinding::getTeamCode);

        List<TeamTargets> teams = new ArrayList<>();
        List<TeamCorrection> corrections = new ArrayList<>();
        for (Map.Entry<String, String> team : names.entrySet()) {
            String key = team.getKey();
            TeamCorrection coverage = correction(team.getValue());
            corrections.add(coverage);
            teams.add(new TeamTargets(team.getValue(), calculator.withGoalCoverage(calculator.summarize(new MeasurableTargetsCalculator.Data(
                byTeamEvents.getOrDefault(key, List.of()),
                byTeamSuggestions.getOrDefault(key, List.of()),
                byTeamAnalysis.getOrDefault(key, List.of()),
                byTeamReviews.getOrDefault(key, List.of()),
                byTeamSessions.getOrDefault(key, List.of()),
                gapKeys(byTeamFindings.getOrDefault(key, List.of())),
                filter::includesInstant, now)), List.of(coverage), false)));
        }
        // Teams with SMART goals but no v1 count as "not started" (they get no card of their own).
        if (filter.allTeams() && coverageHistoryService != null) {
            Set<String> seen = new HashSet<>(names.keySet());
            for (String team : coverageHistoryService.teamsWithGoals()) {
                if (team == null || team.isBlank() || !seen.add(ValidationFilter.key(team))) continue;
                corrections.add(new TeamCorrection(team.trim(), null, null));
            }
        }

        Set<String> inScope = names.keySet();
        Function<String, Boolean> pooled = team -> team != null && inScope.contains(ValidationFilter.key(team));
        TeamTargets overall = new TeamTargets(OVERALL_ID, calculator.withGoalCoverage(calculator.summarize(
            new MeasurableTargetsCalculator.Data(
                events.stream().filter(e -> pooled.apply(e.getTeamId())).toList(),
                suggestions.stream().filter(s -> pooled.apply(s.getTeamCode())).toList(),
                analysisCoverage.stream().filter(c -> pooled.apply(c.getTeamId())).toList(),
                reviews.stream().filter(r -> pooled.apply(r.getTeamId())).toList(),
                sessions.stream().filter(s -> pooled.apply(s.getTeamId())).toList(),
                gapKeys(findings.stream().filter(f -> pooled.apply(f.getTeamCode())).toList()),
                filter::includesInstant, now, data.overviewSessions(), true)), corrections, true));
        return new Result(teams, overall);
    }

    /** One team, all time: the values the audit report's "Measurable Targets" section shows. */
    @Transactional(readOnly = true)
    public TeamTargets forTeam(String teamId) {
        Result result = summarize(ValidationFilter.allTime(List.of(teamId)));
        return result.teams().isEmpty() ? new TeamTargets(teamId, List.of()) : result.teams().get(0);
    }

    private static List<String> gapKeys(List<ContinuityFinding> findings) {
        return findings.stream()
            .map(f -> PrecisionCalculator.gapKey(f.getTeamCode(), FindingFingerprint.of(f)))
            .toList();
    }

    private static void addTeam(Map<String, String> names, String teamId) {
        if (teamId == null || teamId.isBlank()) return;
        names.putIfAbsent(ValidationFilter.key(teamId), teamId.trim());
    }

    private static <T> Map<String, List<T>> groupByTeam(List<T> rows, Function<T, String> team) {
        return rows.stream().filter(row -> team.apply(row) != null)
            .collect(Collectors.groupingBy(row -> ValidationFilter.key(team.apply(row))));
    }
}
