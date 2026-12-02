package com.ieee.evaluator.synctrace.validation.service;

import com.ieee.evaluator.synctrace.validation.model.FindingReview;

import java.time.Instant;
import java.util.*;
import java.util.function.Predicate;

/**
 * Gap-detection precision (target T4, REQ-309):
 * CONFIRMED ÷ (CONFIRMED + DISMISSED).
 * <ul>
 *   <li>Each gap (team + fingerprint) counts once, by its latest decision that has not been
 *       undone; decisions carry forward across analysis runs, so a gap re-detected in a later
 *       run is not counted again.</li>
 *   <li>Anyone who can see the gap (a teacher, or a student on that team) can confirm or dismiss
 *       it; the latest decision is final, no teacher verification needed.</li>
 *   <li>Unreviewed gaps are excluded from the ratio and reported separately: gaps among the
 *       team's current findings with no active decision.</li>
 * </ul>
 */
public final class PrecisionCalculator {

    private PrecisionCalculator() {
    }

    public record Counts(int confirmed, int dismissed, int unreviewed, Double precisionPct) {
        public int reviewed() {
            return confirmed + dismissed;
        }
    }

    /**
     * @param reviews        every decision row for the teams in scope (any time; undone rows included)
     * @param currentGapKeys {@link #gapKey} of each current finding, for the unreviewed count
     * @param inWindow       whether a decision made at that instant falls in the reporting window
     */
    public static Counts compute(Collection<FindingReview> reviews, Collection<String> currentGapKeys,
            Predicate<Instant> inWindow) {
        Map<String, FindingReview> active = activeByGap(reviews);

        int confirmed = 0, dismissed = 0;
        for (FindingReview decision : active.values()) {
            if (!inWindow.test(decision.getDecidedAt())) continue;
            if (FindingReview.CONFIRMED.equals(decision.getDecision())) confirmed++;
            else if (FindingReview.DISMISSED.equals(decision.getDecision())) dismissed++;
        }

        int unreviewed = 0;
        for (String gap : new LinkedHashSet<>(currentGapKeys)) {
            if (!active.containsKey(gap)) unreviewed++;
        }

        int reviewed = confirmed + dismissed;
        Double precision = reviewed == 0 ? null : round1(100.0 * confirmed / reviewed);
        return new Counts(confirmed, dismissed, unreviewed, precision);
    }

    /** Latest active decision per gap, whoever made it. */
    public static Map<String, FindingReview> activeByGap(Collection<FindingReview> reviews) {
        Map<String, FindingReview> latest = new HashMap<>();
        for (FindingReview review : reviews) {
            if (!review.isActive()) continue;
            latest.merge(gapKey(review.getTeamId(), review.getFingerprint()), review,
                (a, b) -> isLater(b, a) ? b : a);
        }
        return latest;
    }

    public static String gapKey(String teamId, String fingerprint) {
        return ValidationFilter.key(teamId) + "|" + fingerprint;
    }

    private static boolean isLater(FindingReview a, FindingReview b) {
        int byTime = a.getDecidedAt().compareTo(b.getDecidedAt());
        if (byTime != 0) return byTime > 0;
        return Objects.requireNonNullElse(a.getId(), 0L) > Objects.requireNonNullElse(b.getId(), 0L);
    }

    private static double round1(double value) {
        return Math.round(value * 10.0) / 10.0;
    }
}
