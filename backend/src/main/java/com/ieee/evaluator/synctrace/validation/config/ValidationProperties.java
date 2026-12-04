package com.ieee.evaluator.synctrace.validation.config;

import com.ieee.evaluator.synctrace.validation.model.MetricCode;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * VALIDATION_TARGETS: the one place every validation target and timing constant lives.
 * Bound from {@code synctrace.validation.*} in application.properties, so a target can be
 * changed (or overridden per environment) without touching code.
 */
@ConfigurationProperties("synctrace.validation")
public record ValidationProperties(Targets targets, Review review) {

    public record Targets(
            long m1MaxMs,
            long m2MaxMs,
            long m3MaxMs,
            double m5MinRate,
            double m7MinCoverage,
            long m8MaxMs,
            double requiredPctWithinTarget,
            /** T4: gap-detection precision, percent. */
            double precisionMinPct,
            /** T6: average active time of one teacher review of a team. */
            long reviewMaxMs,
            /** T2: SMART Goal coverage of the saved traceability matrix, percent. */
            double goalCoverageMinPct,
            /**
             * T2 and T6: teams that must be scored (T2: have a v2; T6: have a finished review)
             * before the pooled result is measurable.
             */
            int minScoredTeams) {

        public Targets {
            if (goalCoverageMinPct <= 0) goalCoverageMinPct = 90;
            if (minScoredTeams <= 0) minScoredTeams = 3;
        }

        /** Duration ceiling for a timed metric (M1, M2, M3, M8); null for rate metrics. */
        public Long maxMsFor(MetricCode metric) {
            return switch (metric) {
                case M1 -> m1MaxMs;
                case M2 -> m2MaxMs;
                case M3 -> m3MaxMs;
                case M8 -> m8MaxMs;
                case M5, M7 -> null;
            };
        }
    }

    /**
     * Teacher review sessions (T6, REQ-407). The team's results page (and the Overview page) beat
     * only while the tab is visible and the teacher was active within {@code idleThresholdMs}.
     *
     * @param heartbeatIntervalMs how often an open, visible, active page beats
     * @param idleThresholdMs     no mouse, key or scroll activity for this long stops the beats
     * @param reviewGapMs         sessions of one teacher on one team at most this far apart form one review
     * @param maxBeatGapMs        the time between two beats counts as active only up to this gap
     * @param staleMs             an open session with no beat for this long is over (at its last beat)
     */
    public record Review(long heartbeatIntervalMs, long idleThresholdMs, long reviewGapMs,
            long maxBeatGapMs, long staleMs) {
        public Review {
            if (heartbeatIntervalMs <= 0) heartbeatIntervalMs = 30_000;
            if (idleThresholdMs <= 0) idleThresholdMs = 120_000;
            if (reviewGapMs <= 0) reviewGapMs = 1_800_000;
            if (maxBeatGapMs <= 0) maxBeatGapMs = 2 * heartbeatIntervalMs;
            if (staleMs <= 0) staleMs = 3 * heartbeatIntervalMs;
        }
    }

    public ValidationProperties {
        if (targets == null) {
            targets = new Targets(300_000, 300_000, 300_000, 70, 100, 10_000, 100, 85, 600_000, 90, 3);
        }
        if (review == null) review = new Review(0, 0, 0, 0, 0);
    }

    public static ValidationProperties defaults() {
        return new ValidationProperties(null, null);
    }
}
