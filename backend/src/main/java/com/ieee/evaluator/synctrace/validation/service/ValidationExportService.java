package com.ieee.evaluator.synctrace.validation.service;

import com.ieee.evaluator.synctrace.model.MappingSuggestion;
import com.ieee.evaluator.synctrace.validation.model.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
import java.util.function.Predicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * One-click export of the measurable SMART Goal targets (T1–T7) and the records behind them.
 * Rendered either as CSV files in a ZIP (summary.csv + one raw CSV per source table) or as one
 * Excel workbook (Summary sheet + one sheet per target). Rows carry team codes and user ids
 * only, never names or emails.
 */
@Service
public class ValidationExportService {

    public record Table(String name, List<String> headers, List<List<Object>> rows) {}

    private static final List<String> EVENT_HEADERS = List.of("id", "team_id", "user_id", "metric_code",
        "operation", "repository_id", "export_format", "analysis_run_id", "started_at", "ended_at",
        "duration_ms", "status", "error_message", "item_count", "created_at");
    private static final List<String> SUGGESTION_HEADERS = List.of("id", "team_id", "stage", "source_id",
        "target_id", "score", "reason", "run_id", "generated_at", "decision", "decided_at", "decided_by",
        "decision_method", "resulting_link_id", "resulting_link_count", "withdrawn_at", "withdrawn_reason",
        "system_rejected");
    private static final List<String> COVERAGE_HEADERS = List.of("id", "analysis_run_id", "team_id",
        "gaps_detected", "gaps_provisional", "gaps_with_explanation", "gaps_with_recommendation",
        "gaps_with_both", "generation_failures", "recommendation_status", "diagnosis_coverage_pct", "created_at");
    private static final List<String> REVIEW_HEADERS = List.of("id", "team_id", "fingerprint", "finding_id",
        "analysis_run_id", "goal_id", "doc_type_from", "doc_type_to", "severity", "description", "decision",
        "reason", "decided_at", "revoked_at");
    private static final List<String> COVERAGE_VERSION_HEADERS = List.of("id", "team_id", "version", "status",
        "goal_coverage_pct", "goals", "active_stages", "covered_cells", "total_cells", "fully_covered_goals",
        "partial_goals", "unmapped_goals", "goals_complete_on_v1_stages", "stage_coverage", "mapping_hash",
        "analysis_run_id", "created_at");
    // page is empty on sessions recorded before tagging (page unknown; T6 leaves them out);
    // active_ms is what T6 counts, duration_ms is open-to-close time.
    private static final List<String> REVIEW_SESSION_HEADERS = List.of("id", "team_id", "page", "teacher_user_id",
        "started_at", "last_activity_at", "ended_at", "end_reason", "active_ms", "duration_ms");
    private static final List<String> OVERVIEW_SESSION_HEADERS = List.of("id", "teacher_user_id",
        "started_at", "last_activity_at", "ended_at", "end_reason", "active_ms", "duration_ms");

    /** Run-time sources: T1 (M1 goal extraction, M2 component extraction, M3 ingestion), T7 (M8 export). */
    private static final Set<String> T1_METRICS = Set.of("M1", "M2", "M3");

    private final MeasurableTargetsService targetsService;
    private final ZoneId serverZone;

    @Autowired
    public ValidationExportService(MeasurableTargetsService targetsService) {
        this(targetsService, ZoneId.systemDefault());
    }

    ValidationExportService(MeasurableTargetsService targetsService, ZoneId serverZone) {
        this.targetsService = targetsService;
        this.serverZone = serverZone;
    }

    public byte[] exportZip(ValidationFilter filter) throws IOException {
        return toZip(tablesFor(filter));
    }

    public byte[] exportExcel(ValidationFilter filter) throws IOException {
        return toExcel(sheetsFor(filter));
    }

    // ── Tables ──────────────────────────────────────────────────────────────

    /** summary.csv plus one raw table per source, named as they appear in the ZIP. */
    public List<Table> tablesFor(ValidationFilter filter) {
        MeasurableTargetsService.Dataset data = targetsService.load(filter);
        MeasurableTargetsService.Result result = targetsService.summarize(filter, data);
        return List.of(
            summaryTable("summary.csv", result),
            eventsTable("run_times.csv", data.events(), e -> T1_METRICS.contains(e.getMetricCode()) || "M8".equals(e.getMetricCode())),
            coverageVersionsTable("goal_coverage_versions.csv", targetsService.coverageVersions(result)),
            suggestionsTable("ai_suggestions.csv", data.suggestions()),
            reviewsTable("finding_reviews.csv", data.reviews()),
            coverageTable("diagnosis_coverage.csv", data.analysisCoverage()),
            reviewSessionsTable("review_sessions.csv", data.reviewSessions()),
            overviewSessionsTable("overview_sessions.csv", data.overviewSessions()));
    }

    /** Summary sheet plus one sheet per target (T1 … T7); T2's sheet is its coverage versions. */
    public List<Table> sheetsFor(ValidationFilter filter) {
        MeasurableTargetsService.Dataset data = targetsService.load(filter);
        MeasurableTargetsService.Result result = targetsService.summarize(filter, data);
        return List.of(
            summaryTable("Summary", result),
            eventsTable("T1 Run times", data.events(), e -> T1_METRICS.contains(e.getMetricCode())),
            coverageVersionsTable("T2 Coverage versions", targetsService.coverageVersions(result)),
            suggestionsTable("T3 AI suggestions", data.suggestions()),
            reviewsTable("T4 Finding reviews", data.reviews()),
            coverageTable("T5 Diagnosis coverage", data.analysisCoverage()),
            reviewSessionsTable("T6 Review sessions", data.reviewSessions()),
            overviewSessionsTable("T6 Overview sessions", data.overviewSessions()),
            eventsTable("T7 Export times", data.events(), e -> "M8".equals(e.getMetricCode())));
    }

    private static final List<String> SUMMARY_HEADERS = List.of("team_id",
        "t1_runs", "t1_latest_s", "t1_avg_s", "t1_max_s", "t1_over_limit", "t1_failed", "t1_met",
        // T2: the average v2 coverage of scored teams; v1/v2 details only on a single team's row.
        "t2_avg_v2_coverage_pct", "t2_scored_teams", "t2_pending_correction_teams", "t2_not_started_teams",
        "t2_teams_met", "t2_v2_active_stages", "t2_v1_pct", "t2_v2_on_v1_stages_pct", "t2_v2_at", "t2_met",
        "t3_acceptance_rate", "t3_accepted", "t3_edited", "t3_rejected", "t3_met",
        "t4_precision_pct", "t4_confirmed", "t4_dismissed", "t4_unreviewed", "t4_met",
        "t5_diagnosis_coverage_pct", "t5_gaps_with_both", "t5_gaps", "t5_latest_run_pct", "t5_met",
        "t6_reviews", "t6_latest_min", "t6_avg_min", "t6_max_min", "t6_over_limit", "t6_met",
        "t7_exports", "t7_latest_s", "t7_avg_s", "t7_max_s", "t7_over_limit", "t7_failed", "t7_met");

    /** One row per team; with more than one team, an "All teams" row pools them. */
    Table summaryTable(String name, MeasurableTargetsService.Result result) {
        List<List<Object>> rows = new ArrayList<>();
        result.teams().forEach(team -> rows.add(summaryRow(team)));
        if (result.teams().size() > 1) rows.add(summaryRow(result.overall()));
        return new Table(name, SUMMARY_HEADERS, rows);
    }

    private static List<Object> summaryRow(TeamTargets team) {
        List<Object> row = new ArrayList<>();
        row.add(team.teamId());
        TargetSummary t1 = team.target(MeasurableTargetsCalculator.T1);
        row.addAll(Arrays.asList(t1.getCount(), seconds(t1.getLatestMs()), seconds(t1.getAverageMs()),
            seconds(t1.getMaxMs()), t1.getOverLimit(), t1.getFailed(), t1.getTargetMet()));
        TargetSummary t2 = team.target(MeasurableTargetsCalculator.T2);
        Map<?, ?> v2 = singleTeamRow(t2);
        row.addAll(Arrays.asList(t2.getValuePct(), t2.getDetails().get("scoredTeams"),
            t2.getDetails().get("pendingTeams"), t2.getDetails().get("notStartedTeams"), t2.getDetails().get("teamsMet"),
            v2 == null ? null : v2.get("activeStages"), v2 == null ? null : v2.get("v1Pct"),
            v2 == null ? null : v2.get("v2OnV1StagesPct"), v2 == null ? null : v2.get("createdAt"), t2.getTargetMet()));
        TargetSummary t3 = team.target(MeasurableTargetsCalculator.T3);
        row.addAll(Arrays.asList(t3.getValuePct(), t3.getDetails().get("accepted"), t3.getDetails().get("edited"),
            t3.getDetails().get("rejected"), t3.getTargetMet()));
        TargetSummary t4 = team.target(MeasurableTargetsCalculator.T4);
        row.addAll(Arrays.asList(t4.getValuePct(), t4.getDetails().get("confirmed"), t4.getDetails().get("dismissed"),
            t4.getDetails().get("unreviewed"), t4.getTargetMet()));
        TargetSummary t5 = team.target(MeasurableTargetsCalculator.T5);
        row.addAll(Arrays.asList(t5.getValuePct(), t5.getDetails().get("gapsWithBoth"),
            t5.getDetails().get("gapsDetected"), t5.getDetails().get("latestRunPct"), t5.getTargetMet()));
        TargetSummary t6 = team.target(MeasurableTargetsCalculator.T6);
        row.addAll(Arrays.asList(t6.getCount(), minutes(t6.getLatestMs()), minutes(t6.getAverageMs()),
            minutes(t6.getMaxMs()), t6.getOverLimit(), t6.getTargetMet()));
        TargetSummary t7 = team.target(MeasurableTargetsCalculator.T7);
        row.addAll(Arrays.asList(t7.getCount(), seconds(t7.getLatestMs()), seconds(t7.getAverageMs()),
            seconds(t7.getMaxMs()), t7.getOverLimit(), t7.getFailed(), t7.getTargetMet()));
        return row;
    }

    /** Every decision ever made, undone ones included. */
    Table reviewsTable(String name, List<FindingReview> reviews) {
        List<List<Object>> rows = reviews.stream().map(r -> Arrays.<Object>asList(
            r.getId(), r.getTeamId(), r.getFingerprint(), r.getFindingId(), r.getAnalysisRunId(), r.getGoalId(),
            r.getDocTypeFrom(), r.getDocTypeTo(), r.getSeverity(), r.getDescription(), r.getDecision(),
            r.getReason(), r.getDecidedAt(), r.getRevokedAt())).toList();
        return new Table(name, REVIEW_HEADERS, rows);
    }

    Table reviewSessionsTable(String name, List<ReviewSession> sessions) {
        List<List<Object>> rows = sessions.stream().map(s -> Arrays.<Object>asList(
            s.getId(), s.getTeamId(), s.getPage(), s.getTeacherUserId(), s.getStartedAt(), s.getLastActivityAt(),
            s.getEndedAt(), s.getEndReason(), s.getActiveMs(), s.getDurationMs())).toList();
        return new Table(name, REVIEW_SESSION_HEADERS, rows);
    }

    Table overviewSessionsTable(String name, List<OverviewSession> sessions) {
        List<List<Object>> rows = sessions.stream().map(s -> Arrays.<Object>asList(
            s.getId(), s.getTeacherUserId(), s.getStartedAt(), s.getLastActivityAt(),
            s.getEndedAt(), s.getEndReason(), s.getActiveMs(), s.getDurationMs())).toList();
        return new Table(name, OVERVIEW_SESSION_HEADERS, rows);
    }

    Table eventsTable(String name, List<ValidationEvent> events, Predicate<ValidationEvent> include) {
        List<List<Object>> rows = events.stream().filter(include).map(e -> Arrays.<Object>asList(
            e.getId(), e.getTeamId(), e.getUserId(), e.getMetricCode(), e.getOperation(), e.getRepositoryId(),
            e.getExportFormat(), e.getAnalysisRunId(), e.getStartedAt(), e.getEndedAt(), e.getDurationMs(),
            e.getStatus(), e.getErrorMessage(), e.getItemCount(), e.getCreatedAt())).toList();
        return new Table(name, EVENT_HEADERS, rows);
    }

    Table suggestionsTable(String name, List<MappingSuggestion> suggestions) {
        // decided_by is the user id; the legacy decided_by column (an email) is never exported.
        List<List<Object>> rows = suggestions.stream().map(s -> Arrays.<Object>asList(
            s.getId(), s.getTeamCode(), StageKeys.toCode(s.getStage()), s.getSourceId(), s.getTargetComponentId(),
            s.getScore(), s.getReason(), s.getRunId(), instant(s.getCreatedAt()),
            s.getStatus() == null ? null : s.getStatus().name().toLowerCase(Locale.ROOT),
            instant(s.getDecidedAt()), s.getDecidedByUserId(), s.getDecisionMethod(), s.getResultingLinkId(),
            s.getResultingLinkCount(), instant(s.getWithdrawnAt()), s.getWithdrawnReason(),
            s.isSystemRejected())).toList();
        return new Table(name, SUGGESTION_HEADERS, rows);
    }

    /** A team's own v2 row from the T2 details; null on the pooled row or without a v2. */
    private static Map<?, ?> singleTeamRow(TargetSummary t2) {
        if (!(t2.getDetails().get("teams") instanceof List<?> teams) || teams.size() != 1) return null;
        return teams.get(0) instanceof Map<?, ?> row ? row : null;
    }

    /** Every T2 coverage version (one per Analyze run) of the teams in the export, all time. */
    Table coverageVersionsTable(String name, List<GoalCoverageVersion> versions) {
        List<List<Object>> rows = versions.stream().map(v -> Arrays.<Object>asList(
            v.getId(), v.getTeamId(), v.getVersion(), v.getStatus(), v.coveragePct(), v.getGoals(),
            v.getActiveStages(), v.getCoveredCells(), v.getTotalCells(), v.getFullyCoveredGoals(),
            v.getPartialGoals(), v.getUnmappedGoals(), v.getGoalsCompleteOnV1Stages(), v.getStageCoverage(), v.getMappingHash(), v.getAnalysisRunId(),
            v.getCreatedAt())).toList();
        return new Table(name, COVERAGE_VERSION_HEADERS, rows);
    }

    Table coverageTable(String name, List<AnalysisCoverage> coverage) {
        List<List<Object>> rows = coverage.stream().map(c -> Arrays.<Object>asList(
            c.getId(), c.getAnalysisRunId(), c.getTeamId(), c.getGapsDetected(), c.getGapsProvisional(),
            c.getGapsWithExplanation(), c.getGapsWithRecommendation(), c.getGapsWithBoth(),
            c.getGenerationFailures(), c.getRecommendationStatus(),
            MeasurableTargetsCalculator.diagnosisCoverage(c), c.getCreatedAt())).toList();
        return new Table(name, COVERAGE_HEADERS, rows);
    }

    private Instant instant(LocalDateTime local) {
        return local == null ? null : local.atZone(serverZone).toInstant();
    }

    /** Minutes with two decimals. */
    private static Double minutes(Long ms) {
        return ms == null ? null : Math.round(ms / 600.0) / 100.0;
    }

    /** Seconds with two decimals (23 ms → 0.02), so short runs never read as zero. */
    private static Double seconds(Long ms) {
        return ms == null ? null : Math.round(ms / 10.0) / 100.0;
    }

    // ── Rendering ───────────────────────────────────────────────────────────

    static byte[] toZip(List<Table> tables) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            for (Table table : tables) {
                zip.putNextEntry(new ZipEntry(table.name()));
                zip.write(toCsv(table).getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    /** CSV with a UTF-8 BOM so Excel opens it with the right encoding (same as the audit export). */
    static String toCsv(Table table) {
        StringBuilder csv = new StringBuilder("﻿");
        appendCsvRow(csv, new ArrayList<>(table.headers()));
        table.rows().forEach(row -> appendCsvRow(csv, row));
        return csv.toString();
    }

    private static void appendCsvRow(StringBuilder csv, List<?> values) {
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) csv.append(',');
            csv.append(escapeCsv(text(values.get(i))));
        }
        csv.append("\r\n");
    }

    private static String text(Object value) {
        if (value == null) return "";
        if (value instanceof Double d) return d == Math.rint(d) && !d.isInfinite() ? String.valueOf(d.longValue()) : d.toString();
        return value.toString();
    }

    static String escapeCsv(String value) {
        String safe = value;
        // Keep spreadsheet apps from evaluating text (e.g. AI-written reasons) as a formula.
        if (!safe.isEmpty() && "=+@\t\r".indexOf(safe.charAt(0)) >= 0) safe = "'" + safe;
        if (safe.contains(",") || safe.contains("\"") || safe.contains("\n") || safe.contains("\r")) {
            return "\"" + safe.replace("\"", "\"\"") + "\"";
        }
        return safe;
    }

    static byte[] toExcel(List<Table> sheets) throws IOException {
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            CellStyle headerStyle = workbook.createCellStyle();
            Font bold = workbook.createFont();
            bold.setBold(true);
            headerStyle.setFont(bold);

            for (Table table : sheets) {
                Sheet sheet = workbook.createSheet(sheetName(table.name()));
                Row header = sheet.createRow(0);
                for (int c = 0; c < table.headers().size(); c++) {
                    Cell cell = header.createCell(c);
                    cell.setCellValue(table.headers().get(c));
                    cell.setCellStyle(headerStyle);
                    sheet.setColumnWidth(c, 18 * 256);
                }
                for (int r = 0; r < table.rows().size(); r++) {
                    Row row = sheet.createRow(r + 1);
                    List<Object> values = table.rows().get(r);
                    for (int c = 0; c < values.size(); c++) {
                        Object value = values.get(c);
                        Cell cell = row.createCell(c);
                        if (value == null) continue;
                        if (value instanceof Number n) cell.setCellValue(n.doubleValue());
                        else if (value instanceof Boolean b) cell.setCellValue(b);
                        else cell.setCellValue(value.toString());
                    }
                }
                sheet.createFreezePane(0, 1);
            }
            workbook.write(out);
            return out.toByteArray();
        }
    }

    /** Excel sheet names: max 31 characters, no []:*?/\ . */
    private static String sheetName(String name) {
        String cleaned = name.replaceAll("[\\[\\]:*?/\\\\]", " ").trim();
        return cleaned.length() > 31 ? cleaned.substring(0, 31).trim() : cleaned;
    }
}
