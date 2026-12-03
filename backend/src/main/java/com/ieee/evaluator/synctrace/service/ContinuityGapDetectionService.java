package com.ieee.evaluator.synctrace.service;

import com.ieee.evaluator.synctrace.model.ContinuityAnalysisRun;
import com.ieee.evaluator.synctrace.model.ContinuityFinding;
import com.ieee.evaluator.synctrace.model.DiagnosticRecommendation;
import com.ieee.evaluator.synctrace.validation.service.FindingFingerprint;
import com.ieee.evaluator.synctrace.model.SmartGoal;
import com.ieee.evaluator.synctrace.model.TraceComponent.DocType;
import com.ieee.evaluator.synctrace.repository.ContinuityAnalysisRunRepository;
import com.ieee.evaluator.synctrace.repository.ContinuityFindingRepository;
import com.ieee.evaluator.synctrace.repository.DiagnosticRecommendationRepository;
import com.ieee.evaluator.synctrace.repository.SmartGoalRepository;
import com.ieee.evaluator.synctrace.service.TraceabilityClusterService.GoalCluster;
import com.ieee.evaluator.synctrace.service.TraceabilityClusterService.TraceIssue;
import com.ieee.evaluator.synctrace.service.GoalGapReviewService.AiGap;
import com.ieee.evaluator.synctrace.service.TraceabilityClusterService.GapCategory;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.*;

@Service
@Slf4j
public class ContinuityGapDetectionService {

    private final ContinuityFindingRepository findingRepository;
    private final DiagnosticRecommendationRepository recommendationRepository;
    private final ContinuityAnalysisRunRepository analysisRunRepository;
    private final SmartGoalRepository goalRepository;
    private final TraceabilityClusterService clusterService;

    public ContinuityGapDetectionService(
            ContinuityFindingRepository findingRepository,
            DiagnosticRecommendationRepository recommendationRepository,
            ContinuityAnalysisRunRepository analysisRunRepository,
            SmartGoalRepository goalRepository,
            TraceabilityClusterService clusterService) {
        this.findingRepository = findingRepository;
        this.recommendationRepository = recommendationRepository;
        this.analysisRunRepository = analysisRunRepository;
        this.goalRepository = goalRepository;
        this.clusterService = clusterService;
    }

    private GoalGapReviewService reviewService;
    private TransactionTemplate transactionTemplate;

    /** The AI goal review; absent (unit tests) means rule checks only. */
    @Autowired(required = false)
    void setGoalGapReviewService(GoalGapReviewService reviewService) {
        this.reviewService = reviewService;
    }

    @Autowired(required = false)
    void setTransactionManager(PlatformTransactionManager transactionManager) {
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * What one gap detection produced. {@code reviewFailedGoals} > 0 means the AI review did not
     * complete for some mapped goals: they got a REVIEW_INCOMPLETE finding and cannot pass.
     */
    public record Result(List<ContinuityFinding> findings, int reviewedGoals, int reviewFailedGoals,
            String reviewFailureReason) {}

    /** Rule checks plus, when available, the AI goal review. */
    public List<ContinuityFinding> detectGaps(String rawTeamCode, Long goalId) {
        return detect(rawTeamCode, goalId, null).findings();
    }

    /**
     * Regenerates the goal-level continuity findings for a team (or a single goal cluster):
     * the coverage rules in the stages the team has reached, then the AI review of each mapped
     * goal. The AI calls run outside any transaction; the old findings are replaced in one
     * short transaction at the end, so a slow AI never holds a database connection.
     *
     * @param sessionId progress stream for the AI review (may be null)
     */
    public Result detect(String rawTeamCode, Long goalId, String sessionId) {
        String teamCode = TeamCodeResolver.normalize(rawTeamCode);
        if (teamCode == null && goalId != null) {
            teamCode = goalRepository.findById(goalId)
                .map(SmartGoal::getTeamCode)
                .map(TeamCodeResolver::normalize)
                .orElse(null);
        }

        List<GoalCluster> teamClusters = teamCode != null
            ? clusterService.clustersForTeam(teamCode)
            : clusterService.buildClusters(goalRepository.findAllByOrderByCreatedAtAscIdAsc(), null);

        List<GoalCluster> targetClusters = teamClusters;
        if (goalId != null) {
            targetClusters = teamClusters.stream()
                .filter(cluster -> cluster.memberGoalIds().contains(goalId))
                .toList();
        }

        // Stages the team has reached: document columns mapped on at least one goal.
        Set<DocType> established = clusterService.establishedDocTypes(teamClusters);
        LocalDateTime detectedAt = LocalDateTime.now();
        List<ContinuityFinding> findings = new ArrayList<>();
        for (GoalCluster cluster : targetClusters) {
            for (TraceIssue issue : clusterService.evaluate(cluster, established)) {
                findings.add(toFinding(teamCode, cluster.id(), issue, detectedAt));
            }
        }

        // AI review per mapped goal (no transaction open while it runs).
        GoalGapReviewService.Outcome outcome = reviewService == null
            ? GoalGapReviewService.Outcome.empty()
            : reviewService.review(teamCode, targetClusters, established, sessionId);
        // In matrix order, so an unchanged mapping lists its issues in the same order every run.
        for (GoalCluster cluster : targetClusters) {
            for (AiGap gap : outcome.gapsByGoal().getOrDefault(cluster.id(), List.of())) {
                findings.add(toFinding(teamCode, cluster.id(), gap, detectedAt));
            }
        }
        for (Long clusterId : outcome.failedGoalIds()) {
            findings.add(toFinding(teamCode, clusterId, new TraceIssue(DocType.PROPOSAL, DocType.SRS,
                ContinuityFinding.Severity.LOW,
                "The AI review of this goal did not complete. Run the analysis again.",
                GapCategory.REVIEW_INCOMPLETE), detectedAt));
        }

        final String runTeamCode = teamCode;
        final List<GoalCluster> clustersToClear = targetClusters;
        List<ContinuityFinding> saved = transactionTemplate == null
            ? replaceFindings(runTeamCode, goalId, clustersToClear, findings, detectedAt)
            : transactionTemplate.execute(status -> replaceFindings(runTeamCode, goalId, clustersToClear, findings, detectedAt));
        return new Result(saved, outcome.gapsByGoal().size(), outcome.failedGoalIds().size(), outcome.failureReason());
    }

    private List<ContinuityFinding> replaceFindings(String teamCode, Long goalId, List<GoalCluster> targetClusters,
            List<ContinuityFinding> findings, LocalDateTime detectedAt) {
        Map<String, DiagnosticRecommendation> previousRecommendations = clearGoalFindings(teamCode, goalId, targetClusters);
        List<ContinuityFinding> savedFindings = findingRepository.saveAll(findings);
        carryRecommendationsForward(savedFindings, previousRecommendations);
        if (teamCode != null) {
            ContinuityAnalysisRun run = analysisRunRepository
                .findByTeamCodeIgnoreCase(teamCode)
                .orElseGet(ContinuityAnalysisRun::new);
            if (run.getTeamCode() == null) run.setTeamCode(teamCode);
            run.setLastAnalyzedAt(detectedAt);
            analysisRunRepository.save(run);
        }
        return savedFindings;
    }

    private ContinuityFinding toFinding(String teamCode, Long goalId, AiGap gap, LocalDateTime detectedAt) {
        ContinuityFinding finding = new ContinuityFinding();
        finding.setTeamCode(teamCode);
        finding.setGoalId(goalId);
        finding.setDocTypeFrom(gap.from());
        finding.setDocTypeTo(gap.to());
        finding.setSeverity(gap.severity());
        finding.setDescription(gap.description());
        finding.setDetectedAt(detectedAt);
        finding.setCategory(gap.category());
        finding.setComponents(gap.components().isEmpty() ? null : String.join(",", gap.components()));
        return finding;
    }

    /**
     * Gives a regenerated finding the recommendation its earlier copy had (same fingerprint: same
     * goal, documents and gap), so an unchanged gap keeps its explanation and fix across runs.
     * Recommendation generation then only asks the AI about findings that are new.
     */
    private void carryRecommendationsForward(List<ContinuityFinding> saved,
            Map<String, DiagnosticRecommendation> previous) {
        if (previous.isEmpty()) return;
        List<DiagnosticRecommendation> copies = new ArrayList<>();
        for (ContinuityFinding finding : saved) {
            DiagnosticRecommendation old = previous.get(FindingFingerprint.of(finding));
            if (old == null || finding.getId() == null) continue;
            DiagnosticRecommendation copy = new DiagnosticRecommendation();
            copy.setFindingId(finding.getId());
            copy.setRootCause(old.getRootCause());
            copy.setRecommendation(old.getRecommendation());
            copy.setPriority(old.getPriority());
            copy.setCreatedAt(old.getCreatedAt());
            copy.setPromptVersion(old.getPromptVersion());
            copies.add(copy);
        }
        if (!copies.isEmpty()) recommendationRepository.saveAll(copies);
    }

    /**
     * Removes the previous goal-level findings (and their recommendations) before regenerating,
     * returning those recommendations by finding fingerprint so unchanged gaps can keep them.
     * Source-code alignment findings (goalId == null) are owned by SourceCodeAlignmentService
     * and are left alone, so running one analysis never silently wipes out the other.
     */
    private Map<String, DiagnosticRecommendation> clearGoalFindings(String teamCode, Long goalId,
            List<GoalCluster> targetClusters) {
        List<ContinuityFinding> stale;
        if (goalId != null) {
            Set<Long> memberIds = new HashSet<>();
            memberIds.add(goalId);
            targetClusters.forEach(cluster -> memberIds.addAll(cluster.memberGoalIds()));
            stale = new ArrayList<>();
            for (Long memberId : memberIds) {
                findingRepository.findByGoalId(memberId).stream()
                    .filter(f -> teamCode == null || teamCode.equalsIgnoreCase(Objects.toString(f.getTeamCode(), "")))
                    .forEach(stale::add);
            }
        } else if (teamCode != null) {
            stale = findingRepository.findByTeamCodeIgnoreCaseOrderByDetectedAtDescIdAsc(teamCode).stream()
                .filter(f -> f.getGoalId() != null)
                .toList();
        } else {
            return Map.of();
        }
        if (stale.isEmpty()) return Map.of();

        Map<String, DiagnosticRecommendation> previous = new HashMap<>();
        List<Long> staleIds = stale.stream().map(ContinuityFinding::getId).filter(Objects::nonNull).toList();
        if (!staleIds.isEmpty()) {
            Map<Long, ContinuityFinding> byId = new HashMap<>();
            stale.forEach(f -> { if (f.getId() != null) byId.put(f.getId(), f); });
            List<DiagnosticRecommendation> recommendations = recommendationRepository.findByFindingIdIn(staleIds);
            for (DiagnosticRecommendation rec : recommendations == null ? List.<DiagnosticRecommendation>of() : recommendations) {
                ContinuityFinding finding = byId.get(rec.getFindingId());
                if (finding != null) previous.putIfAbsent(FindingFingerprint.of(finding), rec);
            }
        }

        stale.stream()
            .map(ContinuityFinding::getId)
            .filter(Objects::nonNull)
            .forEach(recommendationRepository::deleteByFindingId);
        findingRepository.deleteAll(stale);
        return previous;
    }

    private ContinuityFinding toFinding(String teamCode, Long goalId, TraceIssue issue, LocalDateTime detectedAt) {
        ContinuityFinding finding = new ContinuityFinding();
        finding.setTeamCode(teamCode);
        finding.setGoalId(goalId);
        finding.setDocTypeFrom(issue.from());
        finding.setDocTypeTo(issue.to());
        finding.setSeverity(issue.severity());
        finding.setDescription(issue.description());
        finding.setDetectedAt(detectedAt);
        finding.setCategory(issue.category());
        return finding;
    }
}
