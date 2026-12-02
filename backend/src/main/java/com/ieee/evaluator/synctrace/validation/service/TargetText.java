package com.ieee.evaluator.synctrace.validation.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Plain-text rendering of a {@link TargetSummary}, for the audit report's PDF and CSV. */
public final class TargetText {

    private TargetText() {
    }

    public static String target(TargetSummary t) {
        double value = t.getTarget() == null ? 0 : t.getTarget();
        if ("%".equals(t.getTargetUnit())) {
            String pct = number(value) + "%";
            return value >= 100 ? pct : ">= " + pct;
        }
        return "<= " + duration((long) value);
    }

    public static String value(TargetSummary t) {
        if ("%".equals(t.getTargetUnit())) {
            return t.getValuePct() == null ? "No data" : number(t.getValuePct()) + "%";
        }
        if (t.getLatestMs() == null) return "No data";
        return "latest " + duration(t.getLatestMs()) + " · avg " + duration(t.getAverageMs())
            + " · max " + duration(t.getMaxMs());
    }

    public static String detail(TargetSummary t) {
        Map<String, Object> d = t.getDetails();
        return switch (t.getCode()) {
            case MeasurableTargetsCalculator.T1, MeasurableTargetsCalculator.T7 -> {
                List<String> parts = new ArrayList<>();
                parts.add(t.getCount() + (t.getCount() == 1 ? " run" : " runs"));
                parts.add(t.getOverLimit() + " over the limit");
                if (t.getFailed() != null && t.getFailed() > 0) parts.add(t.getFailed() + " failed");
                if (t.getBreakdown() != null) {
                    for (TargetSummary part : t.getBreakdown()) {
                        if (part.getCount() == 0) continue;
                        parts.add(part.getLabel() + ": max " + duration(part.getMaxMs()));
                    }
                }
                yield String.join("; ", parts);
            }
            case MeasurableTargetsCalculator.T2 -> d.get("coveredCells") + " of " + d.get("totalCells")
                + " cells over " + t.getCount() + (t.getCount() == 1 ? " goal" : " goals")
                + " and " + d.get("activeStages") + " active stages; " + d.get("fullyCoveredGoals") + " fully covered, "
                + d.get("partialGoals") + " partial, " + d.get("unmappedGoals") + " unmapped";
            case MeasurableTargetsCalculator.T3 -> d.get("accepted") + " accepted, " + d.get("edited") + " edited, "
                + d.get("rejected") + " rejected, " + d.get("pending") + " pending";
            case MeasurableTargetsCalculator.T4 -> d.get("confirmed") + " confirmed, " + d.get("dismissed")
                + " dismissed; " + d.get("unreviewed") + " unreviewed";
            case MeasurableTargetsCalculator.T5 -> d.get("gapsWithBoth") + " of " + d.get("gapsDetected")
                + " gaps over " + t.getCount() + " runs"
                + (d.get("latestRunPct") == null ? "" : "; latest run " + number(((Number) d.get("latestRunPct")).doubleValue()) + "%");
            case MeasurableTargetsCalculator.T6 -> t.getCount() + (t.getCount() == 1 ? " session, " : " sessions, ")
                + t.getOverLimit() + " over the limit"
                + (asInt(d.get("inProgress")) > 0 ? ", " + d.get("inProgress") + " in progress" : "");
            default -> "";
        };
    }

    public static String result(TargetSummary t) {
        if (t.getTargetMet() == null) return "No data";
        return t.getTargetMet() ? "Met" : "Not met";
    }

    static String duration(Long ms) {
        if (ms == null) return "—";
        if (ms < 1_000) return ms + " ms";
        if (ms < 60_000) return number(Math.round(ms / 100.0) / 10.0) + " s";
        long minutes = ms / 60_000;
        long seconds = Math.round((ms % 60_000) / 1000.0);
        return minutes + " min" + (seconds == 0 ? "" : " " + seconds + " s");
    }

    private static String number(double value) {
        return value == Math.rint(value) ? String.valueOf((long) value) : String.valueOf(value);
    }

    private static int asInt(Object value) {
        return value instanceof Number n ? n.intValue() : 0;
    }
}
