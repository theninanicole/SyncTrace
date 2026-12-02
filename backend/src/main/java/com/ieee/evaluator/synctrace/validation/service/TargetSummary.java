package com.ieee.evaluator.synctrace.validation.service;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One measurable SMART Goal target (T1–T7) for one team or for all teams pooled. Shared by the
 * Metrics page, the metric exports and the audit report's "Measurable Targets" section, so all
 * three always show the same values. Fields that do not apply stay null and are left out.
 */
@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class TargetSummary {
    private String code;
    private String label;
    /** Milliseconds for timed targets, percent for rate targets. */
    private Double target;
    /** "ms" or "%". */
    private String targetUnit;
    /** "max" (value must stay at or under the target) or "min" (at or over). */
    private String direction;

    /** Runs, sessions, suggestions or reviewed gaps behind the value. */
    private int count;

    // Timed targets (T1, T6, T7)
    private Long latestMs;
    private Long averageMs;
    private Long maxMs;
    private Integer overLimit;
    private Integer failed;
    private Double pctWithinTarget;

    // Rate targets (T3, T4, T5)
    private Double valuePct;

    /** true = Met, false = Not met, null = No data. */
    private Boolean targetMet;

    /** Target-specific counts (confirmed / dismissed / unreviewed, accepted / edited / rejected, …). */
    private Map<String, Object> details = new LinkedHashMap<>();

    /** T1 per operation, T7 per export format. */
    private List<TargetSummary> breakdown;

    public TargetSummary detail(String key, Object value) {
        details.put(key, value);
        return this;
    }

    public void addBreakdown(TargetSummary part) {
        if (breakdown == null) breakdown = new ArrayList<>();
        breakdown.add(part);
    }
}
