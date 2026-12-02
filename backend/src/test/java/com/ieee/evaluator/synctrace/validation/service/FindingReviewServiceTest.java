package com.ieee.evaluator.synctrace.validation.service;

import com.ieee.evaluator.synctrace.model.ContinuityFinding;
import com.ieee.evaluator.synctrace.model.TraceComponent.DocType;
import com.ieee.evaluator.synctrace.validation.model.FindingReview;
import com.ieee.evaluator.synctrace.validation.repository.FindingReviewRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Decisions carry forward to the same gap in later runs; undo and supersede keep history. */
class FindingReviewServiceTest {

    private final List<FindingReview> store = new ArrayList<>();
    private FindingReviewService service;

    private static final FindingReviewService.Reviewer TEACHER =
        new FindingReviewService.Reviewer("TEACHER", "uuid-t", "t@example.edu");
    private static final FindingReviewService.Reviewer STUDENT =
        new FindingReviewService.Reviewer("STUDENT", "uuid-s", "s@example.edu");
    private static final FindingReviewService.Reviewer OTHER_STUDENT =
        new FindingReviewService.Reviewer("STUDENT", "uuid-s2", "s2@example.edu");

    @BeforeEach
    void setUp() {
        FindingReviewRepository repository = mock(FindingReviewRepository.class);
        when(repository.save(any())).thenAnswer(invocation -> {
            FindingReview review = invocation.getArgument(0);
            if (!store.contains(review)) {
                review.setId((long) store.size() + 1);
                store.add(review);
            }
            return review;
        });
        when(repository.findByTeamIdIgnoreCaseAndFingerprintOrderByDecidedAtAscIdAsc(anyString(), anyString()))
            .thenAnswer(invocation -> store.stream()
                .filter(r -> r.getTeamId().equalsIgnoreCase(invocation.getArgument(0))
                    && r.getFingerprint().equals(invocation.getArgument(1))).toList());
        when(repository.findByTeamIdIgnoreCaseOrderByDecidedAtAscIdAsc(anyString()))
            .thenAnswer(invocation -> store.stream()
                .filter(r -> r.getTeamId().equalsIgnoreCase(invocation.getArgument(0))).toList());
        service = new FindingReviewService(repository, Clock.fixed(Instant.parse("2026-11-25T01:00:00Z"), ZoneOffset.UTC));
    }

    private static ContinuityFinding finding(long id, String runId) {
        ContinuityFinding f = new ContinuityFinding();
        f.setId(id);
        f.setTeamCode("TEAM-A");
        f.setGoalId(7L);
        f.setDocTypeFrom(DocType.SRS);
        f.setDocTypeTo(DocType.SDD);
        f.setDescription("UC-01 has no class diagram.");
        f.setAnalysisRunId(runId);
        return f;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> review(ContinuityFinding f) {
        return (Map<String, Object>) f.getReview();
    }

    @Test
    void aDecisionCarriesForwardToTheSameGapInALaterRun() {
        service.decide(finding(1, "run-1"), "confirmed", null, TEACHER);

        ContinuityFinding rerun = finding(42, "run-2"); // regenerated with a new id
        service.attach(List.of(rerun), "TEAM-A", "uuid-t");

        assertEquals("CONFIRMED", review(rerun).get("status"));
        Map<String, Object> decision = (Map<String, Object>) review(rerun).get("decision");
        assertEquals(true, decision.get("carriedForward"));
        assertEquals("run-1", decision.get("analysisRunId"));
        assertEquals(true, decision.get("byYou"));
        assertEquals("run-1", store.get(0).getAnalysisRunId(), "the decision records its run");
    }

    @Test
    void aDifferentGapIsNotAffected() {
        service.decide(finding(1, "run-1"), "CONFIRMED", null, TEACHER);
        ContinuityFinding other = finding(2, "run-1");
        other.setDescription("UC-02 has no test case.");
        service.attach(List.of(other), "TEAM-A", null);
        assertEquals("UNREVIEWED", review(other).get("status"));
    }

    @Test
    void aStudentDecisionIsFinalWithoutTeacherVerification() {
        ContinuityFinding f = finding(1, "run-1");
        service.decide(f, "DISMISSED", "  Covered by TC-04 ", STUDENT);
        service.attach(List.of(f), "TEAM-A", "uuid-t");
        assertEquals("DISMISSED", review(f).get("status"));
        assertEquals("Covered by TC-04", store.get(0).getReason());
        assertEquals("STUDENT", store.get(0).getReviewerRole());
    }

    @Test
    void aNewDecisionReplacesTheCurrentOneWhoeverMadeItAndKeepsHistory() {
        ContinuityFinding f = finding(1, "run-1");
        service.decide(f, "DISMISSED", "false alarm", TEACHER);
        service.decide(f, "CONFIRMED", "ignored for confirmations", STUDENT);

        assertEquals(2, store.size());
        assertNotNull(store.get(0).getRevokedAt(), "the student's decision replaced the teacher's");
        assertNull(store.get(1).getRevokedAt());
        assertNull(store.get(1).getReason(), "a reason is only kept for dismissals");
        service.attach(List.of(f), "TEAM-A", null);
        assertEquals("CONFIRMED", review(f).get("status"));
    }

    @Test
    void anyoneCanUndoTheCurrentDecisionWithoutDeletingIt() {
        ContinuityFinding f = finding(1, "run-1");
        service.decide(f, "CONFIRMED", null, TEACHER);

        assertTrue(service.undo(f, OTHER_STUDENT), "a teammate can undo the teacher's decision");
        assertNotNull(store.get(0).getRevokedAt());
        assertFalse(service.undo(f, TEACHER), "nothing left to undo");
        assertEquals(1, store.size(), "nothing is deleted");
        service.attach(List.of(f), "TEAM-A", null);
        assertEquals("UNREVIEWED", review(f).get("status"));
    }

    @Test
    void anUnknownDecisionIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> service.decide(finding(1, "r"), "MAYBE", null, TEACHER));
        assertTrue(store.isEmpty());
    }
}
