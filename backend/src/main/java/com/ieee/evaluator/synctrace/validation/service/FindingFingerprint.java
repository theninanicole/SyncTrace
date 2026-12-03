package com.ieee.evaluator.synctrace.validation.service;

import com.ieee.evaluator.synctrace.model.ContinuityFinding;
import com.ieee.evaluator.synctrace.service.TraceabilityClusterService;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;

/**
 * Identifies "the same gap" across analysis runs. Gap detection is rule-based, so re-running it
 * on an unchanged mapping regenerates an identical finding (same goal cluster, documents and
 * text) under a new id; the fingerprint lets a review decision carry forward to it.
 */
public final class FindingFingerprint {

    private FindingFingerprint() {
    }

    public static String of(ContinuityFinding finding) {
        return of(finding.getTeamCode(), finding.getGoalId(),
            finding.getDocTypeFrom() == null ? null : finding.getDocTypeFrom().name(),
            finding.getDocTypeTo() == null ? null : finding.getDocTypeTo().name(),
            identity(finding));
    }

    /**
     * AI goal-review findings are worded differently on every run, so they are identified by
     * their category and the components they name (the same gap on the same components is the
     * same gap). A missing requirement may name no component; its text is used then. Rule
     * findings keep using their deterministic description.
     */
    private static String identity(ContinuityFinding finding) {
        String category = finding.getCategory();
        if (category == null || !TraceabilityClusterService.GapCategory.AI.contains(category)) {
            return TraceabilityClusterService.earlierRuleText(finding.getDescription());
        }
        String components = finding.getComponents();
        if (components != null && (TraceabilityClusterService.GapCategory.MISSING_REQUIREMENT.equals(category)
                || components.matches("(?s).*\\bobjective:\\d+:[A-Z_]+.*"))) {
            // A missing requirement is the transaction (and kind) that lacks it; the related components
            // listed beside it may differ between runs and don't change which gap it is.
            String markers = java.util.Arrays.stream(components.split(","))
                .map(String::trim).filter(c -> c.startsWith("objective:"))
                .collect(java.util.stream.Collectors.joining(","));
            if (!markers.isEmpty()) components = markers;
        }
        return "ai:" + category + ":" + (components == null || components.isBlank()
            ? finding.getDescription()
            : components);
    }

    public static String of(String teamCode, Long goalId, String docTypeFrom, String docTypeTo, String description) {
        String key = String.join("|",
            ValidationFilter.key(teamCode),
            Objects.toString(goalId, "-"),
            Objects.toString(docTypeFrom, "-"),
            Objects.toString(docTypeTo, "-"),
            normalize(description));
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String normalize(String text) {
        return text == null ? "" : text.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }
}
