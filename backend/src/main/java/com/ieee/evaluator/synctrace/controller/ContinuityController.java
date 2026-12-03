package com.ieee.evaluator.synctrace.controller;

import com.ieee.evaluator.synctrace.model.ContinuityFinding;
import com.ieee.evaluator.synctrace.model.ContinuityAnalysisRun;
import com.ieee.evaluator.synctrace.model.DiagnosticRecommendation;
import com.ieee.evaluator.synctrace.repository.ContinuityFindingRepository;
import com.ieee.evaluator.synctrace.repository.ContinuityAnalysisRunRepository;
import com.ieee.evaluator.synctrace.service.ContinuityGapDetectionService;
import com.ieee.evaluator.synctrace.service.ContinuityReadinessService;
import com.ieee.evaluator.synctrace.service.DiagnosticRecommendationService;
import com.ieee.evaluator.synctrace.service.SourceCodeAlignmentService;
import com.ieee.evaluator.synctrace.service.SyncTraceAccessGuard;
import com.ieee.evaluator.synctrace.service.TeamAnalysisLock;
import com.ieee.evaluator.synctrace.validation.model.ValidationEvent;
import com.ieee.evaluator.synctrace.validation.model.ValidationOperation;
import com.ieee.evaluator.synctrace.validation.service.FindingReviewService;
import com.ieee.evaluator.synctrace.validation.service.GoalCoverageHistoryService;
import com.ieee.evaluator.synctrace.validation.service.ValidationContext;
import com.ieee.evaluator.synctrace.validation.service.ValidationRecorder;
import com.ieee.evaluator.synctrace.validation.service.ValidationTiming;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.time.Duration;

@RestController
@RequestMapping("/api/synctrace/continuity")
public class ContinuityController {

    private final SourceCodeAlignmentService alignmentService;
    private final ContinuityGapDetectionService gapDetectionService;
    private final ContinuityReadinessService readinessService;
    private final DiagnosticRecommendationService recommendationService;
    private final ContinuityFindingRepository findingRepository;
    private final ContinuityAnalysisRunRepository analysisRunRepository;
    private final SyncTraceAccessGuard accessGuard;
    private final TeamAnalysisLock analysisLock;

    public ContinuityController(
            SourceCodeAlignmentService alignmentService,
            ContinuityGapDetectionService gapDetectionService,
            ContinuityReadinessService readinessService,
            DiagnosticRecommendationService recommendationService,
            ContinuityFindingRepository findingRepository,
            ContinuityAnalysisRunRepository analysisRunRepository,
            SyncTraceAccessGuard accessGuard,
            TeamAnalysisLock analysisLock) {
        this.alignmentService = alignmentService;
        this.gapDetectionService = gapDetectionService;
        this.readinessService = readinessService;
        this.recommendationService = recommendationService;
        this.findingRepository = findingRepository;
        this.analysisRunRepository = analysisRunRepository;
        this.accessGuard = accessGuard;
        this.analysisLock = analysisLock;
    }

    private ValidationTiming validationTiming = ValidationTiming.passThrough();
    private ValidationRecorder validationRecorder;

    @Autowired(required = false)
    void setValidationMetrics(ValidationTiming validationTiming, ValidationRecorder validationRecorder) {
        this.validationTiming = validationTiming;
        this.validationRecorder = validationRecorder;
    }

    private GoalCoverageHistoryService coverageHistoryService;

    @Autowired(required = false)
    void setGoalCoverageHistoryService(GoalCoverageHistoryService coverageHistoryService) {
        this.coverageHistoryService = coverageHistoryService;
    }

    private FindingReviewService reviewService;

    @Autowired(required = false)
    void setFindingReviewService(FindingReviewService reviewService) {
        this.reviewService = reviewService;
    }

    /** REQ-309: every finding records the analysis run that produced it. */
    private List<ContinuityFinding> tagRun(List<ContinuityFinding> findings, String analysisRunId) {
        if (findings == null || findings.isEmpty()) return findings;
        findings.forEach(finding -> finding.setAnalysisRunId(analysisRunId));
        return findingRepository.saveAll(findings);
    }

    /** Attaches each finding's Confirm / Dismiss state (decisions carry forward across runs). */
    private List<ContinuityFinding> withReviews(List<ContinuityFinding> findings, String teamCode) {
        if (reviewService == null) return findings;
        return reviewService.attach(findings, teamCode);
    }

    private void recordCoverage(String teamCode, String analysisRunId, String status) {
        if (validationRecorder != null) validationRecorder.recordCoverage(teamCode, analysisRunId, status);
    }

    /** The client sends one analysisRunId for both steps of a run; without one, each request is its own run. */
    private static String runId(Object requested) {
        String value = requested == null ? null : String.valueOf(requested).trim();
        if (value == null || value.isEmpty()) return UUID.randomUUID().toString();
        return value.length() > 64 ? value.substring(0, 64) : value;
    }

    // Students can run and read analysis, but only ever for their own team.
    @ExceptionHandler(SyncTraceAccessGuard.AccessDeniedException.class)
    public ResponseEntity<?> handleAccessDenied(SyncTraceAccessGuard.AccessDeniedException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", e.getMessage()));
    }

    private String scopedTeamCode(String requestedTeamCode) {
        return accessGuard.resolveEffectiveTeamCode(requestedTeamCode);
    }

    @PostMapping("/align")
    public ResponseEntity<?> analyzeSourceCodeAlignment(@RequestBody Map<String, String> payload) {
        try {
            String teamCode = scopedTeamCode(payload.get("teamCode"));
            String model = payload.get("model");
            String sessionId = payload.get("sessionId");

            if (teamCode == null || teamCode.isBlank()) {
                return ResponseEntity.badRequest().body(Map.of("error", "teamCode is required"));
            }

            // Recorded under M6 as ALIGNMENT, but not counted toward the M6 target.
            String analysisRunId = runId(payload.get("analysisRunId"));
            List<ContinuityFinding> findings = validationTiming.time(ValidationOperation.ALIGNMENT,
                ValidationContext.forTeam(teamCode).analysisRunId(analysisRunId),
                () -> alignmentService.analyzeAlignment(teamCode, model, sessionId), List::size);
            findings = withReviews(tagRun(findings, analysisRunId), teamCode);

            return ResponseEntity.ok(Map.of("findings", findings, "count", findings.size()));
        } catch (SyncTraceAccessGuard.AccessDeniedException e) {
            return handleAccessDenied(e);
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", "Alignment analysis failed: " + e.getMessage()));
        }
    }

    @PostMapping("/detect-gaps")
    public ResponseEntity<?> detectContinuityGaps(@RequestBody Map<String, Object> payload) {
        try {
            String teamCode = scopedTeamCode((String) payload.get("teamCode"));
            Long goalId = payload.get("goalId") != null ? ((Number) payload.get("goalId")).longValue() : null;

            // Teachers and students can both run analysis now; serialize per team so two
            // overlapping runs can't both insert and leave duplicate findings.
            final String scopedTeam = teamCode;
            // M6 step 1: includes waiting for the team's analysis lock.
            String analysisRunId = runId(payload.get("analysisRunId"));
            // The Results page uses its progress session id as the run id; the AI goal review
            // streams "Reviewed goal 2 of 5" on it.
            String sessionId = payload.get("analysisRunId") == null ? null : String.valueOf(payload.get("analysisRunId"));
            ContinuityGapDetectionService.Result result = validationTiming.time(ValidationOperation.GAP_DETECTION,
                    ValidationContext.forTeam(scopedTeam).analysisRunId(analysisRunId),
                    () -> analysisLock.run(scopedTeam, () -> gapDetectionService.detect(scopedTeam, goalId, sessionId)),
                    r -> r.findings().size());
            List<ContinuityFinding> findings = withReviews(tagRun(result.findings(), analysisRunId), scopedTeam);
            // T2: each team-wide Analyze run is the next version of the team's goal coverage.
            if (goalId == null && validationRecorder != null) {
                validationRecorder.recordGoalCoverageVersion(scopedTeam, analysisRunId);
            }

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("findings", findings);
            body.put("count", findings.size());
            body.put("aiReview", Map.of(
                "reviewedGoals", result.reviewedGoals(),
                "failedGoals", result.reviewFailedGoals()));
            if (result.reviewFailedGoals() > 0) {
                body.put("warning", "The AI review did not complete for " + result.reviewFailedGoals()
                    + (result.reviewFailedGoals() == 1 ? " goal" : " goals")
                    + ". Coverage checks were saved; those goals can't pass until the analysis is run again."
                    + (result.reviewFailureReason() == null ? "" : " (" + result.reviewFailureReason() + ")"));
            }
            return ResponseEntity.ok(body);
        } catch (SyncTraceAccessGuard.AccessDeniedException e) {
            return handleAccessDenied(e);
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", "Gap detection failed: " + e.getMessage()));
        }
    }

    @PostMapping("/recommendations")
    public ResponseEntity<?> generateRecommendations(@RequestBody Map<String, String> payload) {
        try {
            String teamCode = scopedTeamCode(payload.get("teamCode"));
            String model = payload.get("model");
            String sessionId = payload.get("sessionId");

            if (teamCode == null || teamCode.isBlank()) {
                return ResponseEntity.badRequest().body(Map.of("error", "teamCode is required"));
            }

            // M6 step 2 (AI) and, whatever its outcome, the M7 coverage snapshot of this run.
            ValidationContext metric = ValidationContext.forTeam(teamCode)
                .analysisRunId(runId(payload.get("analysisRunId")));
            List<DiagnosticRecommendation> recommendations;
            try {
                recommendations = validationTiming.time(ValidationOperation.RECOMMENDATIONS, metric,
                    () -> recommendationService.generateRecommendations(teamCode, model, sessionId), List::size);
            } catch (Exception e) {
                String status = ValidationTiming.statusOf(e, metric);
                if (status != null) recordCoverage(teamCode, metric.analysisRunId(), status);
                throw e;
            }
            recordCoverage(teamCode, metric.analysisRunId(), ValidationEvent.SUCCESS);

            return ResponseEntity.ok(Map.of("recommendations", recommendations, "count", recommendations.size()));
        } catch (SyncTraceAccessGuard.AccessDeniedException e) {
            return handleAccessDenied(e);
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", "Recommendation generation failed: " + e.getMessage()));
        }
    }

    @GetMapping("/findings/{teamCode}")
    public ResponseEntity<?> getFindings(@PathVariable String teamCode) {
        teamCode = scopedTeamCode(teamCode);
        try {
            List<ContinuityFinding> findings = withReviews(
                findingRepository.findByTeamCodeIgnoreCaseOrderByDetectedAtDescIdAsc(teamCode.trim()), teamCode.trim());
            return ResponseEntity.ok(Map.of("findings", findings, "count", findings.size()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", "Failed to fetch findings: " + e.getMessage()));
        }
    }

    // ── REQ-309: Confirm / Dismiss a finding ────────────────────────────────

    /**
     * Marks a finding CONFIRMED or DISMISSED (optional reason for a dismissal). Teachers may review
     * any team's findings; students only their own team's. The latest decision is final either way.
     */
    @PostMapping("/findings/{findingId}/review")
    public ResponseEntity<?> reviewFinding(@PathVariable Long findingId, @RequestBody Map<String, Object> payload) {
        ContinuityFinding finding = scopedFinding(findingId);
        if (finding == null) return findingNotFound();
        Object decision = payload.get("decision");
        Object reason = payload.get("reason");
        try {
            reviewService.decide(finding, decision == null ? null : String.valueOf(decision),
                reason == null ? null : String.valueOf(reason));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
        teamChanged(finding.getTeamCode());
        return ResponseEntity.ok(reviewedFinding(finding));
    }

    /** Undoes the gap's current decision, whoever made it. */
    @DeleteMapping("/findings/{findingId}/review")
    public ResponseEntity<?> undoFindingReview(@PathVariable Long findingId) {
        ContinuityFinding finding = scopedFinding(findingId);
        if (finding == null) return findingNotFound();
        reviewService.undo(finding);
        teamChanged(finding.getTeamCode());
        return ResponseEntity.ok(reviewedFinding(finding));
    }

    /** The finding, if the caller's team scope allows it; a student asking for another team's gets 403. */
    private ContinuityFinding scopedFinding(Long findingId) {
        if (reviewService == null) throw new IllegalStateException("Finding reviews are unavailable.");
        ContinuityFinding finding = findingRepository.findById(findingId).orElse(null);
        // Checked before revealing whether the finding exists for students.
        if (accessGuard.isStudent()) {
            String ownTeam = scopedTeamCode(null);
            if (finding == null || finding.getTeamCode() == null || !ownTeam.trim().equalsIgnoreCase(finding.getTeamCode().trim())) {
                throw new SyncTraceAccessGuard.AccessDeniedException("You can only review your own team's findings.");
            }
        } else {
            scopedTeamCode(finding == null ? null : finding.getTeamCode());
        }
        return finding;
    }

    private static ResponseEntity<?> findingNotFound() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Finding not found. Re-run the analysis and try again."));
    }

    private Map<String, Object> reviewedFinding(ContinuityFinding finding) {
        withReviews(List.of(finding), finding.getTeamCode());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("findingId", finding.getId());
        body.put("review", finding.getReview());
        return body;
    }

    private void teamChanged(String teamCode) {
        if (validationRecorder != null) validationRecorder.teamChanged(teamCode);
    }

    /**
     * The team's SMART Goal coverage versions (one per Analyze run), oldest first, each labelled
     * INITIAL / IMPROVED / SAME / WORSENED against the one before it.
     */
    @GetMapping("/coverage-versions/{teamCode}")
    public ResponseEntity<?> getCoverageVersions(@PathVariable String teamCode) {
        teamCode = scopedTeamCode(teamCode);
        if (teamCode == null || teamCode.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "teamCode is required"));
        }
        if (coverageHistoryService == null) return ResponseEntity.ok(Map.of("versions", List.of()));
        // The version is saved in the background right after Analyze; let a just-finished run land.
        if (validationRecorder != null) validationRecorder.awaitIdle(Duration.ofSeconds(2));
        List<Map<String, Object>> versions = coverageHistoryService.history(teamCode).stream().map(v -> {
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
        }).toList();
        return ResponseEntity.ok(Map.of("versions", versions));
    }

    @GetMapping("/analysis-status/{teamCode}")
    public ResponseEntity<?> getAnalysisStatus(@PathVariable String teamCode) {
        teamCode = scopedTeamCode(teamCode);
        try {
            if (teamCode == null || teamCode.isBlank()) {
                return ResponseEntity.badRequest().body(Map.of("error", "teamCode is required"));
            }

            return ResponseEntity.ok(analysisRunRepository.findByTeamCodeIgnoreCase(teamCode.trim())
                    .map(ContinuityAnalysisRun::getLastAnalyzedAt)
                    .map(lastAnalyzedAt -> Map.of("lastAnalyzedAt", lastAnalyzedAt))
                    .orElseGet(() -> Collections.singletonMap("lastAnalyzedAt", null)));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", "Failed to fetch analysis status: " + e.getMessage()));
        }
    }

    @GetMapping("/recommendations/{teamCode}")
    public ResponseEntity<?> getRecommendations(@PathVariable String teamCode) {
        teamCode = scopedTeamCode(teamCode);
        try {
            if (teamCode == null || teamCode.isBlank()) {
                return ResponseEntity.badRequest().body(Map.of("error", "teamCode is required"));
            }

            List<DiagnosticRecommendation> recommendations = recommendationService.getRecommendationsForTeam(teamCode);
            return ResponseEntity.ok(Map.of("recommendations", recommendations, "count", recommendations.size()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", "Failed to fetch recommendations: " + e.getMessage()));
        }
    }

    @GetMapping("/summary/{teamCode}")
    public ResponseEntity<?> getReadinessSummary(@PathVariable String teamCode) {
        teamCode = scopedTeamCode(teamCode);
        try {
            if (teamCode == null || teamCode.isBlank()) {
                return ResponseEntity.badRequest().body(Map.of("error", "teamCode is required"));
            }

            return ResponseEntity.ok(readinessService.getTeamReadinessSummary(teamCode));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", "Failed to build readiness summary: " + e.getMessage()));
        }
    }
}
