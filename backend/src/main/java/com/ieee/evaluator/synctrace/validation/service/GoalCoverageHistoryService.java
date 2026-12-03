package com.ieee.evaluator.synctrace.validation.service;

import com.ieee.evaluator.synctrace.model.ContinuityFinding;
import com.ieee.evaluator.synctrace.model.TraceComponent.DocType;
import com.ieee.evaluator.synctrace.repository.ContinuityFindingRepository;
import com.ieee.evaluator.synctrace.service.TraceabilityClusterService;
import com.ieee.evaluator.synctrace.service.TraceabilityClusterService.GoalCluster;
import com.ieee.evaluator.synctrace.validation.model.GoalCoverageVersion;
import com.ieee.evaluator.synctrace.validation.repository.GoalCoverageVersionRepository;
import com.ieee.evaluator.synctrace.validation.service.MeasurableTargetsCalculator.GoalCoverage;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * T2 version history: after each team-wide Analyze run, saves the team's SMART Goal coverage
 * as the next version and labels it against the previous one (INITIAL / IMPROVED / SAME /
 * WORSENED). Versions are never cleared when links change; they are the correction history.
 */
@Service
public class GoalCoverageHistoryService {

    private final GoalCoverageVersionRepository repository;
    private final TraceabilityClusterService clusterService;

    private ContinuityFindingRepository findingRepository;
    private FindingReviewService reviewService;

    @Autowired(required = false)
    void setFindingRepository(ContinuityFindingRepository findingRepository) {
        this.findingRepository = findingRepository;
    }

    @Autowired(required = false)
    void setFindingReviewService(FindingReviewService reviewService) {
        this.reviewService = reviewService;
    }

    public GoalCoverageHistoryService(GoalCoverageVersionRepository repository,
            TraceabilityClusterService clusterService) {
        this.repository = repository;
        this.clusterService = clusterService;
    }

    /**
     * Saves the team's current coverage as its next version. A team with no stage started has
     * nothing to measure, so no version is saved (its first version is the first analysis with
     * mappings). Returns the saved version, or null when none was saved.
     */
    @Transactional
    public GoalCoverageVersion record(String teamId, String analysisRunId, Instant at) {
        if (teamId == null || teamId.isBlank()) return null;
        String team = teamId.trim();
        List<GoalCluster> clusters = clusterService.clustersForTeam(team);
        Set<DocType> stages = clusterService.establishedDocTypes(clusters);
        List<ContinuityFinding> openFindings = openFindings(team);
        GoalCoverage coverage = GoalCoverage.of(clusters, stages, openFindings);
        if (coverage.totalCells() == 0) return null;
        Map<String, Integer> byStage = GoalCoverage.coveredByStage(clusters, stages, openFindings);

        GoalCoverageVersion previous = repository.findTopByTeamIdIgnoreCaseOrderByVersionDescIdDesc(team).orElse(null);
        GoalCoverageVersion version = new GoalCoverageVersion();
        version.setTeamId(team);
        version.setVersion(previous == null ? 1 : previous.getVersion() + 1);
        version.setAnalysisRunId(analysisRunId);
        version.setGoals(coverage.goals());
        version.setActiveStages(coverage.activeStages());
        version.setCoveredCells(coverage.coveredCells());
        version.setTotalCells(coverage.totalCells());
        version.setFullyCoveredGoals(coverage.fullyCoveredGoals());
        version.setPartialGoals(coverage.partialGoals());
        version.setUnmappedGoals(coverage.unmappedGoals());
        version.setStageCoverage(GoalCoverageVersion.formatStages(byStage));
        version.setMappingHash(mappingHash(clusters));
        version.setStatus(GoalCoverageVersion.label(previous == null ? null : previous.stageCoverageMap(), byStage));
        version.setCreatedAt(at);
        return repository.save(version);
    }

    /**
     * The team's current findings (the latest analysis) minus the ones dismissed in review, which
     * were judged false positives and so don't stop a stage from realizing the goal.
     */
    private List<ContinuityFinding> openFindings(String team) {
        if (findingRepository == null) return List.of();
        List<ContinuityFinding> findings = findingRepository.findByTeamCodeIgnoreCaseOrderByDetectedAtDescIdAsc(team);
        if (reviewService == null || findings.isEmpty()) return findings;
        Set<Long> dismissed = reviewService.dismissedFindingIds(findings, team);
        return findings.stream().filter(f -> !dismissed.contains(f.getId())).toList();
    }

    /**
     * SHA-256 over the team's sorted goal → component links (goal id, stage, component id), so
     * two versions with the same links have the same hash whatever order they were loaded in.
     */
    static String mappingHash(List<GoalCluster> clusters) {
        List<String> links = new ArrayList<>();
        for (GoalCluster cluster : clusters) {
            cluster.componentsByDocType().forEach((stage, components) -> components.forEach(component ->
                links.add(cluster.id() + ":" + stage.name() + ":" + component.getId())));
        }
        Collections.sort(links);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(String.join("\n", links).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    /** The hash of the team's links as they are now, to tell whether its newest version is current. */
    @Transactional(readOnly = true)
    public String currentMappingHash(String teamId) {
        if (teamId == null || teamId.isBlank()) return null;
        return mappingHash(clusterService.clustersForTeam(teamId.trim()));
    }

    /** A team's versions, oldest first. */
    @Transactional(readOnly = true)
    public List<GoalCoverageVersion> history(String teamId) {
        if (teamId == null || teamId.isBlank()) return List.of();
        return repository.findByTeamIdIgnoreCaseOrderByVersionAscIdAsc(teamId.trim());
    }
}
