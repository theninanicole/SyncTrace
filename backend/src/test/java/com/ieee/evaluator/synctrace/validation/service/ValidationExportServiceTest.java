package com.ieee.evaluator.synctrace.validation.service;

import com.ieee.evaluator.synctrace.model.MappingSuggestion;
import com.ieee.evaluator.synctrace.repository.ContinuityFindingRepository;
import com.ieee.evaluator.synctrace.repository.MappingSuggestionRepository;
import com.ieee.evaluator.synctrace.validation.config.ValidationProperties;
import com.ieee.evaluator.synctrace.validation.model.*;
import com.ieee.evaluator.synctrace.validation.repository.*;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ValidationExportServiceTest {

    private ValidationExportService exportService;

    @BeforeEach
    void setUp() {
        ValidationEventRepository events = mock(ValidationEventRepository.class);
        MappingSuggestionRepository suggestions = mock(MappingSuggestionRepository.class);
        AnalysisCoverageRepository coverage = mock(AnalysisCoverageRepository.class);

        ValidationEvent event = new ValidationEvent();
        event.setId(1L);
        event.setTeamId("TEAM-A");
        event.setUserId("uuid-1");
        event.setMetricCode("M1");
        event.setOperation("GOAL_EXTRACTION");
        event.setStartedAt(Instant.parse("2026-11-25T01:00:00Z"));
        event.setEndedAt(Instant.parse("2026-11-25T01:00:12Z"));
        event.setDurationMs(12_000);
        event.setStatus("success");
        when(events.findByStartedAtGreaterThanEqualAndStartedAtLessThanOrderByStartedAtAscIdAsc(any(), any()))
            .thenReturn(List.of(event));

        MappingSuggestion suggestion = new MappingSuggestion();
        suggestion.setId(3L);
        suggestion.setTeamCode("TEAM-A");
        suggestion.setStage("PROPOSAL_SRS");
        suggestion.setSourceId(1L);
        suggestion.setTargetComponentId(10L);
        suggestion.setReason("=HYPERLINK(\"x\") looks, like a match");
        suggestion.setStatus(MappingSuggestion.Status.REJECTED);
        suggestion.setDecidedBy("student@example.edu");          // email: must never be exported
        suggestion.setDecidedByUserId("uuid-3");
        suggestion.setCreatedAt(LocalDateTime.of(2026, 11, 25, 1, 6));
        when(suggestions.findByCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByCreatedAtAscIdAsc(any(), any()))
            .thenReturn(List.of(suggestion));

        AnalysisCoverage run = new AnalysisCoverage();
        run.setId(4L);
        run.setAnalysisRunId("run-1");
        run.setTeamId("TEAM-A");
        run.setGapsDetected(2);
        run.setGapsWithBoth(2);
        run.setRecommendationStatus("success");
        when(coverage.findByCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByCreatedAtAscIdAsc(any(), any()))
            .thenReturn(List.of(run));

        FindingReviewRepository reviews = mock(FindingReviewRepository.class);
        FindingReview review = new FindingReview();
        review.setId(5L);
        review.setTeamId("TEAM-A");
        review.setFingerprint("fp-1");
        review.setDecision(FindingReview.CONFIRMED);
        review.setDecidedAt(Instant.parse("2026-11-25T01:20:00Z"));
        when(reviews.findAllByOrderByDecidedAtAscIdAsc()).thenReturn(List.of(review));

        ReviewSessionRepository reviewSessions = mock(ReviewSessionRepository.class);
        ReviewSession reviewSession = new ReviewSession();
        reviewSession.setId(6L);
        reviewSession.setTeamId("TEAM-A");
        reviewSession.setPage(ReviewSession.TEAM_RESULTS);
        reviewSession.setActiveMs(360_000L);
        reviewSession.setTeacherUserId("uuid-teacher");
        reviewSession.setStartedAt(Instant.parse("2026-11-25T02:00:00Z"));
        reviewSession.setLastActivityAt(Instant.parse("2026-11-25T02:06:00Z"));
        reviewSession.setLastHeartbeatAt(Instant.parse("2026-11-25T02:06:00Z"));
        reviewSession.end(Instant.parse("2026-11-25T02:06:00Z"), ReviewSession.LEFT);
        when(reviewSessions.findByStartedAtGreaterThanEqualAndStartedAtLessThanOrderByStartedAtAscIdAsc(any(), any()))
            .thenReturn(List.of(reviewSession));

        MeasurableTargetsService targets = new MeasurableTargetsService(events, suggestions, coverage,
            reviews, reviewSessions, mock(ContinuityFindingRepository.class), ValidationProperties.defaults());
        exportService = new ValidationExportService(targets, ZoneOffset.UTC);
    }

    private static Map<String, String> unzip(byte[] zip) throws Exception {
        Map<String, String> files = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                files.put(entry.getName(), new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return files;
    }

    @Test
    void zipHasTheTargetSummaryAndOneRawCsvPerSource() throws Exception {
        Map<String, String> files = unzip(exportService.exportZip(ValidationFilter.allTime(List.of())));

        assertEquals(List.of("summary.csv", "run_times.csv", "goal_coverage_versions.csv", "ai_suggestions.csv",
            "finding_reviews.csv", "diagnosis_coverage.csv", "review_sessions.csv", "overview_sessions.csv"),
            new ArrayList<>(files.keySet()));

        String[] summary = files.get("summary.csv").replace("\uFEFF", "").split("\r\n");
        List<String> header = List.of(summary[0].split(","));
        List<String> row = List.of(summary[1].split(",", -1));
        assertEquals("team_id", header.get(0));
        assertEquals("TEAM-A", row.get(0));
        assertEquals("1", row.get(header.indexOf("t1_runs")));
        assertEquals("12", row.get(header.indexOf("t1_max_s")));
        assertEquals("true", row.get(header.indexOf("t1_met")));
        // T2 reads v1 and v2; with no history service here the team is not started (no data).
        assertTrue(header.contains("t2_avg_v2_coverage_pct"));
        assertEquals("", row.get(header.indexOf("t2_avg_v2_coverage_pct")));
        assertEquals("0", row.get(header.indexOf("t2_scored_teams")));
        assertEquals("1", row.get(header.indexOf("t2_not_started_teams")));
        assertEquals("", row.get(header.indexOf("t2_met")));
        assertEquals("0", row.get(header.indexOf("t3_acceptance_rate")));
        assertEquals("100", row.get(header.indexOf("t4_precision_pct")));
        assertEquals("100", row.get(header.indexOf("t5_diagnosis_coverage_pct")));
        assertEquals("6", row.get(header.indexOf("t6_latest_min")));
        assertEquals("true", row.get(header.indexOf("t6_met")));
        assertEquals("", row.get(header.indexOf("t7_met")), "no exports recorded: No data");
        assertFalse(summary[0].contains("m4") || summary[0].contains("m6"), "M4 and M6 are not targets");

        assertTrue(files.get("ai_suggestions.csv").contains("proposal_srs"));
        assertTrue(files.get("ai_suggestions.csv").contains("uuid-3"));
        assertTrue(files.get("finding_reviews.csv").contains("fp-1"));
        assertTrue(files.get("review_sessions.csv").contains("360000"));
        assertTrue(files.get("review_sessions.csv").contains("team_results"));
    }

    @Test
    void exportsContainNoEmails() throws Exception {
        for (String content : unzip(exportService.exportZip(ValidationFilter.allTime(List.of()))).values()) {
            assertFalse(content.contains("@"), content);
        }
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(
                exportService.exportExcel(ValidationFilter.allTime(List.of()))))) {
            for (Sheet sheet : workbook) {
                for (Row row : sheet) {
                    for (Cell cell : row) {
                        assertFalse(cell.toString().contains("@"), sheet.getSheetName() + ": " + cell);
                    }
                }
            }
        }
    }

    @Test
    void workbookHasASummarySheetAndOneSheetPerTarget() throws Exception {
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(
                exportService.exportExcel(ValidationFilter.allTime(List.of()))))) {
            assertEquals(9, workbook.getNumberOfSheets());
            assertEquals("Summary", workbook.getSheetAt(0).getSheetName());
            // T6 has two sheets (review, Overview sessions).
            List<String> targets = List.of("T1", "T2", "T3", "T4", "T5", "T6", "T6", "T7");
            for (int i = 1; i <= 8; i++) {
                String name = workbook.getSheetAt(i).getSheetName();
                assertTrue(name.startsWith(targets.get(i - 1)), name);
            }
            assertEquals("TEAM-A", workbook.getSheetAt(0).getRow(1).getCell(0).getStringCellValue());
            assertEquals(1, workbook.getSheet(workbook.getSheetAt(1).getSheetName()).getLastRowNum()); // one T1 run
        }
    }

    @Test
    void csvEscapingQuotesAndDefusesFormulas() {
        assertEquals("plain", ValidationExportService.escapeCsv("plain"));
        assertEquals("\"a,b\"", ValidationExportService.escapeCsv("a,b"));
        assertEquals("\"say \"\"hi\"\"\"", ValidationExportService.escapeCsv("say \"hi\""));
        assertEquals("'=1+1", ValidationExportService.escapeCsv("=1+1"));
    }
}
