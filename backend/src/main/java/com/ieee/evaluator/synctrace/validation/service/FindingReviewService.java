package com.ieee.evaluator.synctrace.validation.service;

import com.ieee.evaluator.synctrace.model.ContinuityFinding;
import com.ieee.evaluator.synctrace.validation.model.FindingReview;
import com.ieee.evaluator.synctrace.validation.repository.FindingReviewRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.*;

/**
 * Confirm / Dismiss decisions on continuity gap findings (REQ-309). Each gap has one shared
 * decision: anyone in scope (a teacher, or a student on the team) can set, change or undo it, and
 * the latest decision is final. Callers must have checked team scope first (ContinuityController
 * does, through SyncTraceAccessGuard).
 */
@Service
public class FindingReviewService {

    /** The caller, as far as reviews care. The role is recorded for history only. */
    public record Reviewer(String role, String userId, String email) {
        public boolean isTeacher() {
            return FindingReview.TEACHER.equals(role);
        }
    }

    private static final int MAX_REASON = 500;

    private final FindingReviewRepository reviewRepository;
    private final Clock clock;

    @Autowired
    public FindingReviewService(FindingReviewRepository reviewRepository) {
        this(reviewRepository, Clock.systemUTC());
    }

    FindingReviewService(FindingReviewRepository reviewRepository, Clock clock) {
        this.reviewRepository = reviewRepository;
        this.clock = clock;
    }

    /** Records a decision; it replaces the gap's current decision, whoever made it. */
    @Transactional
    public FindingReview decide(ContinuityFinding finding, String decision, String reason, Reviewer reviewer) {
        String normalized = decision == null ? "" : decision.trim().toUpperCase(Locale.ROOT);
        if (!FindingReview.CONFIRMED.equals(normalized) && !FindingReview.DISMISSED.equals(normalized)) {
            throw new IllegalArgumentException("decision must be CONFIRMED or DISMISSED");
        }
        Instant now = clock.instant();
        String fingerprint = FindingFingerprint.of(finding);
        revokeActive(finding.getTeamCode(), fingerprint, reviewer, now);

        FindingReview review = new FindingReview();
        review.setTeamId(finding.getTeamCode());
        review.setFingerprint(fingerprint);
        review.setFindingId(finding.getId());
        review.setAnalysisRunId(finding.getAnalysisRunId());
        review.setGoalId(finding.getGoalId());
        review.setDocTypeFrom(finding.getDocTypeFrom() == null ? null : finding.getDocTypeFrom().name());
        review.setDocTypeTo(finding.getDocTypeTo() == null ? null : finding.getDocTypeTo().name());
        review.setSeverity(finding.getSeverity() == null ? null : finding.getSeverity().name());
        review.setDescription(finding.getDescription());
        review.setDecision(normalized);
        String trimmedReason = reason == null || reason.isBlank() ? null : reason.trim();
        // A reason is optional and only kept for dismissals.
        if (FindingReview.DISMISSED.equals(normalized) && trimmedReason != null) {
            review.setReason(trimmedReason.length() > MAX_REASON ? trimmedReason.substring(0, MAX_REASON) : trimmedReason);
        }
        review.setReviewerUserId(reviewer.userId());
        review.setReviewerEmail(reviewer.email());
        review.setReviewerRole(reviewer.isTeacher() ? FindingReview.TEACHER : FindingReview.STUDENT);
        review.setDecidedAt(now);
        return reviewRepository.save(review);
    }

    /** Undoes the gap's current decision, whoever made it. Returns false when there was nothing to undo. */
    @Transactional
    public boolean undo(ContinuityFinding finding, Reviewer reviewer) {
        return revokeActive(finding.getTeamCode(), FindingFingerprint.of(finding), reviewer, clock.instant()) > 0;
    }

    private int revokeActive(String teamId, String fingerprint, Reviewer reviewer, Instant at) {
        int revoked = 0;
        for (FindingReview review : reviewRepository.findByTeamIdIgnoreCaseAndFingerprintOrderByDecidedAtAscIdAsc(teamId, fingerprint)) {
            if (!review.isActive()) continue;
            review.setRevokedAt(at);
            review.setRevokedByUserId(reviewer.userId());
            reviewRepository.save(review);
            revoked++;
        }
        return revoked;
    }

    /** Sets {@code review} on each finding from the team's stored decisions (carried forward by fingerprint). */
    @Transactional(readOnly = true)
    public List<ContinuityFinding> attach(List<ContinuityFinding> findings, String teamCode, String viewerUserId) {
        if (findings == null || findings.isEmpty() || teamCode == null) return findings;
        List<FindingReview> reviews = reviewRepository.findByTeamIdIgnoreCaseOrderByDecidedAtAscIdAsc(teamCode.trim());
        Map<String, FindingReview> active = PrecisionCalculator.activeByGap(reviews);
        for (ContinuityFinding finding : findings) {
            String fingerprint = FindingFingerprint.of(finding);
            String key = PrecisionCalculator.gapKey(finding.getTeamCode(), fingerprint);
            finding.setReview(view(finding, active.get(key), viewerUserId));
        }
        return findings;
    }

    /**
     * Whether each finding's gap is currently DISMISSED (its active decision, carried forward by
     * fingerprint). A dismissed gap was judged a false positive, so it should not count against
     * a team's status or readiness; CONFIRMED and unreviewed gaps still count.
     */
    @Transactional(readOnly = true)
    public Set<Long> dismissedFindingIds(List<ContinuityFinding> findings, String teamCode) {
        if (findings == null || findings.isEmpty() || teamCode == null) return Set.of();
        List<FindingReview> reviews = reviewRepository.findByTeamIdIgnoreCaseOrderByDecidedAtAscIdAsc(teamCode.trim());
        if (reviews.isEmpty()) return Set.of();
        Map<String, FindingReview> active = PrecisionCalculator.activeByGap(reviews);
        Set<Long> dismissed = new HashSet<>();
        for (ContinuityFinding finding : findings) {
            FindingReview decision = active.get(PrecisionCalculator.gapKey(finding.getTeamCode(), FindingFingerprint.of(finding)));
            if (decision != null && FindingReview.DISMISSED.equals(decision.getDecision()) && finding.getId() != null) {
                dismissed.add(finding.getId());
            }
        }
        return dismissed;
    }

    public Map<String, Object> view(ContinuityFinding finding, FindingReview decision, String viewerUserId) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("status", decision == null ? "UNREVIEWED" : decision.getDecision());
        view.put("decision", decisionView(finding, decision, viewerUserId));
        return view;
    }

    private static Map<String, Object> decisionView(ContinuityFinding finding, FindingReview review, String viewerUserId) {
        if (review == null) return null;
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("decision", review.getDecision());
        view.put("reason", review.getReason());
        view.put("role", review.getReviewerRole());
        view.put("reviewer", review.getReviewerEmail());
        view.put("byYou", viewerUserId != null && viewerUserId.equals(review.getReviewerUserId()));
        view.put("decidedAt", review.getDecidedAt());
        view.put("analysisRunId", review.getAnalysisRunId());
        // Made on this gap in an earlier analysis run and carried forward to this finding.
        view.put("carriedForward", review.getFindingId() != null && !review.getFindingId().equals(finding.getId()));
        return view;
    }
}
