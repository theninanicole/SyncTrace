package com.ieee.evaluator.synctrace.validation.service;

import com.ieee.evaluator.synctrace.model.ContinuityFinding;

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
            finding.getDescription());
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
