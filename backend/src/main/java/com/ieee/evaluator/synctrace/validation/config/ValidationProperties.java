package com.ieee.evaluator.synctrace.validation.config;

import com.ieee.evaluator.synctrace.validation.model.MetricCode;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * VALIDATION_TARGETS: the one place every validation target and timing constant lives.
 * Bound from {@code synctrace.validation.*} in application.properties, so a target can be
 * changed (or overridden per environment) without touching code.
 */
@ConfigurationProperties("synctrace.validation")
public record ValidationProperties(Targets targets, long heartbeatIntervalMs, long idleGapMs, Review review) {

    public record Targets(
            long m1MaxMs,
            long m2MaxMs,
            long m3MaxMs,
            long m4MaxMs,
            double m5MinRate,
            long m6MaxMs,
            double m7MinCoverage,
            long m8MaxMs,
            double requiredPctWithinTarget,
            /** T4: gap-detection precision, percent. */
            double precisionMinPct,
            /** T6: one teacher monitoring-and-review session of a team. */
            long reviewMaxMs,
            /** T2: SMART Goal coverage of the saved traceability matrix, percent. */
            double goalCoverageMinPct) {

        public Targets {
            if (goalCoverageMinPct <= 0) goalCoverageMinPct = 90;
        }

        /** Duration ceiling for a timed metric (M1, M2, M3, M4, M6, M8); null for rate metrics. */
        public Long maxMsFor(MetricCode metric) {
            return switch (metric) {
                case M1 -> m1MaxMs;
                case M2 -> m2MaxMs;
                case M3 -> m3MaxMs;
                case M4 -> m4MaxMs;
                case M6 -> m6MaxMs;
                case M8 -> m8MaxMs;
                case M5, M7 -> null;
            };
        }
    }

    /**
     * Teacher review sessions (T6, REQ-407).
     *
     * @param heartbeatIntervalMs how often the Results page reports that it is open
     * @param idleCutoffMs        no interaction for this long ends the session at the last interaction
     * @param staleMs             no heartbeat for this long means the page is gone (closed abruptly)
     */
    public record Review(long heartbeatIntervalMs, long idleCutoffMs, long staleMs) {
        public Review {
            if (heartbeatIntervalMs <= 0) heartbeatIntervalMs = 60_000;
            if (idleCutoffMs <= 0) idleCutoffMs = 1_800_000;
            if (staleMs <= 0) staleMs = 3 * heartbeatIntervalMs;
        }
    }

    public ValidationProperties {
        if (targets == null) {
            targets = new Targets(300_000, 300_000, 300_000, 900_000, 70, 60_000, 100, 10_000, 100, 85, 600_000, 90);
        }
        if (heartbeatIntervalMs <= 0) heartbeatIntervalMs = 30_000;
        if (idleGapMs <= 0) idleGapMs = 120_000;
        if (review == null) review = new Review(0, 0, 0);
    }

    public static ValidationProperties defaults() {
        return new ValidationProperties(null, 0, 0, null);
    }
}
