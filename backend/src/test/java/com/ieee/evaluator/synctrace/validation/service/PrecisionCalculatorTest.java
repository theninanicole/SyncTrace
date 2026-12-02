package com.ieee.evaluator.synctrace.validation.service;

import com.ieee.evaluator.synctrace.validation.model.FindingReview;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** T4 gap-detection precision = CONFIRMED ÷ (CONFIRMED + DISMISSED), whoever decided. */
class PrecisionCalculatorTest {

    private static final Instant T0 = Instant.parse("2026-11-25T01:00:00Z");
    private long nextId = 1;

    private FindingReview review(String team, String fingerprint, String role, String decision, int minute) {
        FindingReview r = new FindingReview();
        r.setId(nextId++);
        r.setTeamId(team);
        r.setFingerprint(fingerprint);
        r.setReviewerRole(role);
        r.setReviewerUserId("uuid-" + role.toLowerCase());
        r.setDecision(decision);
        r.setDecidedAt(T0.plusSeconds(60L * minute));
        return r;
    }

    private static String gap(String team, String fingerprint) {
        return PrecisionCalculator.gapKey(team, fingerprint);
    }

    @Test
    void teacherAndStudentDecisionsBothCount() {
        List<FindingReview> reviews = List.of(
            review("TEAM-A", "g1", FindingReview.TEACHER, FindingReview.CONFIRMED, 1),
            review("TEAM-A", "g2", FindingReview.TEACHER, FindingReview.CONFIRMED, 2),
            review("TEAM-A", "g3", FindingReview.STUDENT, FindingReview.CONFIRMED, 3),
            review("TEAM-A", "g4", FindingReview.STUDENT, FindingReview.DISMISSED, 4));

        PrecisionCalculator.Counts counts = PrecisionCalculator.compute(reviews, List.of(), at -> true);

        assertEquals(3, counts.confirmed());
        assertEquals(1, counts.dismissed());
        assertEquals(75.0, counts.precisionPct());
    }

    @Test
    void unreviewedFindingsAreExcludedFromTheRatioButCounted() {
        List<FindingReview> reviews = List.of(
            review("TEAM-A", "g1", FindingReview.TEACHER, FindingReview.CONFIRMED, 1));
        List<String> current = List.of(gap("TEAM-A", "g1"), gap("TEAM-A", "g2"), gap("TEAM-A", "g3"));

        PrecisionCalculator.Counts counts = PrecisionCalculator.compute(reviews, current, at -> true);

        assertEquals(100.0, counts.precisionPct(), "two unreviewed gaps do not lower precision");
        assertEquals(2, counts.unreviewed());
    }

    @Test
    void theLatestDecisionOnAGapWinsWhoeverMadeIt() {
        FindingReview student = review("TEAM-A", "g1", FindingReview.STUDENT, FindingReview.DISMISSED, 1);
        List<FindingReview> reviews = new ArrayList<>(List.of(student));
        List<String> current = List.of(gap("TEAM-A", "g1"));

        PrecisionCalculator.Counts before = PrecisionCalculator.compute(reviews, current, at -> true);
        assertEquals(1, before.dismissed(), "a student dismissal counts without teacher verification");
        assertEquals(0, before.unreviewed());

        // A teacher changes it: the earlier decision is revoked, the gap counts once.
        student.setRevokedAt(T0.plusSeconds(120));
        reviews.add(review("TEAM-A", "g1", FindingReview.TEACHER, FindingReview.CONFIRMED, 2));
        PrecisionCalculator.Counts changed = PrecisionCalculator.compute(reviews, current, at -> true);
        assertEquals(1, changed.confirmed());
        assertEquals(0, changed.dismissed());
        assertEquals(100.0, changed.precisionPct());
    }

    @Test
    void theLatestActiveDecisionWinsAndUndoRemovesIt() {
        FindingReview first = review("TEAM-A", "g1", FindingReview.TEACHER, FindingReview.DISMISSED, 1);
        FindingReview changed = review("TEAM-A", "g1", FindingReview.TEACHER, FindingReview.CONFIRMED, 2);
        PrecisionCalculator.Counts counts = PrecisionCalculator.compute(List.of(first, changed), List.of(), at -> true);
        assertEquals(1, counts.confirmed());
        assertEquals(0, counts.dismissed());

        changed.setRevokedAt(T0.plusSeconds(300));
        first.setRevokedAt(T0.plusSeconds(120));
        PrecisionCalculator.Counts undone = PrecisionCalculator.compute(List.of(first, changed), List.of(gap("TEAM-A", "g1")), at -> true);
        assertNull(undone.precisionPct(), "no reviewed gaps: No data");
        assertEquals(1, undone.unreviewed());
    }

    @Test
    void aGapReDetectedInLaterRunsCountsOnce() {
        // Same fingerprint reviewed once; the re-run regenerated it twice.
        List<FindingReview> reviews = List.of(review("TEAM-A", "g1", FindingReview.TEACHER, FindingReview.CONFIRMED, 1));
        PrecisionCalculator.Counts counts = PrecisionCalculator.compute(reviews,
            List.of(gap("TEAM-A", "g1"), gap("team-a", "g1")), at -> true);
        assertEquals(1, counts.confirmed());
        assertEquals(0, counts.unreviewed(), "carried forward: the re-detected gap is already reviewed");
    }

    @Test
    void teamsAreKeptApartAndTheWindowAppliesToTheDecisionTime() {
        List<FindingReview> reviews = List.of(
            review("TEAM-A", "g1", FindingReview.TEACHER, FindingReview.CONFIRMED, 1),
            review("TEAM-B", "g1", FindingReview.TEACHER, FindingReview.DISMISSED, 30));
        PrecisionCalculator.Counts early = PrecisionCalculator.compute(reviews, List.of(),
            at -> at.isBefore(T0.plusSeconds(600)));
        assertEquals(1, early.confirmed());
        assertEquals(0, early.dismissed());
        assertEquals(100.0, early.precisionPct());
    }
}
