package com.ieee.evaluator.synctrace.service;

import com.ieee.evaluator.service.AiProvider;
import com.ieee.evaluator.service.ProgressEmitter;
import com.ieee.evaluator.synctrace.model.ContinuityFinding;
import com.ieee.evaluator.synctrace.model.DiagnosticRecommendation;
import com.ieee.evaluator.synctrace.model.TraceComponent.DocType;
import com.ieee.evaluator.synctrace.repository.ContinuityFindingRepository;
import com.ieee.evaluator.synctrace.repository.DiagnosticRecommendationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Pure unit tests (no Spring context) so these run without a database or Google credentials.
 */
@ExtendWith(MockitoExtension.class)
class DiagnosticRecommendationServiceTest {

    @Mock private ContinuityFindingRepository findingRepository;
    @Mock private DiagnosticRecommendationRepository recommendationRepository;
    @Mock private ProgressEmitter progressEmitter;
    @Mock private AiProvider openAiProvider;

    private DiagnosticRecommendationService service;

    private static final String TEAM_CODE = "2026-SEM1-IT01-01";

    @BeforeEach
    void setUp() {
        lenient().when(openAiProvider.getProviderName()).thenReturn("openai");
        service = new DiagnosticRecommendationService(
                findingRepository, recommendationRepository, progressEmitter, List.of(openAiProvider));
    }

    @Test
    void generateRecommendationsReturnsEmptyListWithoutCallingAiWhenNoFindingsExist() throws Exception {
        when(findingRepository.findByTeamCodeIgnoreCaseOrderByDetectedAtDescIdAsc(TEAM_CODE)).thenReturn(List.of());

        List<DiagnosticRecommendation> recommendations = service.generateRecommendations(TEAM_CODE, "openai", null);

        assertTrue(recommendations.isEmpty());
        verify(openAiProvider, never()).complete(anyString());
        verify(recommendationRepository, never()).save(any());
    }

    @Test
    void generateRecommendationsParsesAiResponseIntoSavedRecommendations() throws Exception {
        ContinuityFinding finding = new ContinuityFinding();
        finding.setId(5L);
        finding.setTeamCode(TEAM_CODE);
        finding.setSeverity(ContinuityFinding.Severity.HIGH);
        finding.setDocTypeFrom(DocType.SRS);
        finding.setDocTypeTo(DocType.SDD);
        finding.setDescription("Missing SDD coverage");

        when(findingRepository.findByTeamCodeIgnoreCaseOrderByDetectedAtDescIdAsc(TEAM_CODE)).thenReturn(List.of(finding));
        when(openAiProvider.complete(anyString())).thenReturn(
                "[{\"findingId\":5,\"rootCause\":\"No design doc mapped\",\"recommendation\":\"Add an SDD component\",\"priority\":\"HIGH\"}]");
        when(recommendationRepository.save(any(DiagnosticRecommendation.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        List<DiagnosticRecommendation> recommendations = service.generateRecommendations(TEAM_CODE, "openai", null);

        assertEquals(1, recommendations.size());
        DiagnosticRecommendation saved = recommendations.get(0);
        assertEquals(5L, saved.getFindingId());
        assertEquals("No design doc mapped", saved.getRootCause());
        assertEquals("Add an SDD component", saved.getRecommendation());
        assertEquals("HIGH", saved.getPriority());
    }

    @Test
    void generateRecommendationsKeepsExistingRecommendationsAndOnlyAsksAboutNewFindings() throws Exception {
        ContinuityFinding kept = new ContinuityFinding();
        kept.setId(5L);
        kept.setTeamCode(TEAM_CODE);
        kept.setSeverity(ContinuityFinding.Severity.HIGH);
        kept.setDocTypeFrom(DocType.SRS);
        kept.setDocTypeTo(DocType.SDD);
        kept.setDescription("Missing SDD coverage");
        ContinuityFinding fresh = new ContinuityFinding();
        fresh.setId(6L);
        fresh.setTeamCode(TEAM_CODE);
        fresh.setSeverity(ContinuityFinding.Severity.MEDIUM);
        fresh.setDocTypeFrom(DocType.SRS);
        fresh.setDocTypeTo(DocType.STD);
        fresh.setDescription("Missing STD coverage");
        DiagnosticRecommendation existing = new DiagnosticRecommendation();
        existing.setFindingId(5L);
        existing.setRecommendation("Add a class diagram");
        existing.setPromptVersion(DiagnosticRecommendationService.PROMPT_VERSION);

        when(findingRepository.findByTeamCodeIgnoreCaseOrderByDetectedAtDescIdAsc(TEAM_CODE)).thenReturn(List.of(kept, fresh));
        when(recommendationRepository.findByFindingIdIn(List.of(5L, 6L))).thenReturn(List.of(existing));
        when(openAiProvider.complete(anyString())).thenReturn(
                "[{\"findingNumber\":1,\"rootCause\":\"No test\",\"recommendation\":\"Add a test case\",\"priority\":\"MEDIUM\"}]");
        when(recommendationRepository.save(any(DiagnosticRecommendation.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        List<DiagnosticRecommendation> recommendations = service.generateRecommendations(TEAM_CODE, "openai", null);

        assertEquals(2, recommendations.size());
        assertEquals("Add a class diagram", recommendations.get(0).getRecommendation());
        assertEquals(6L, recommendations.get(1).getFindingId());
        verify(openAiProvider).complete(argThat(prompt -> prompt.contains("Missing STD coverage")
                && !prompt.contains("Missing SDD coverage")));
        verify(recommendationRepository, never()).deleteByFindingId(anyLong());
    }

    @Test
    void generateRecommendationsSkipsAiWhenEveryFindingAlreadyHasARecommendation() throws Exception {
        ContinuityFinding finding = new ContinuityFinding();
        finding.setId(5L);
        finding.setTeamCode(TEAM_CODE);
        DiagnosticRecommendation existing = new DiagnosticRecommendation();
        existing.setFindingId(5L);
        existing.setPromptVersion(DiagnosticRecommendationService.PROMPT_VERSION);

        when(findingRepository.findByTeamCodeIgnoreCaseOrderByDetectedAtDescIdAsc(TEAM_CODE)).thenReturn(List.of(finding));
        when(recommendationRepository.findByFindingIdIn(List.of(5L))).thenReturn(List.of(existing));

        assertEquals(List.of(existing), service.generateRecommendations(TEAM_CODE, "openai", null));
        verify(openAiProvider, never()).complete(anyString());
    }

    @Test
    void generateRecommendationsThrowsWhenNoProviderMatchesRequestedModel() {
        assertThrows(IllegalStateException.class,
                () -> service.generateRecommendations(TEAM_CODE, "unknown-model", null));
    }

    @Test
    void generateRecommendationsEmitsProgressErrorWhenNoProviderMatchesRequestedModel() {
        String sessionId = "session-1";

        assertThrows(IllegalStateException.class,
                () -> service.generateRecommendations(TEAM_CODE, "unknown-model", sessionId));

        verify(progressEmitter).error(eq(sessionId), anyString());
    }

    @Test
    void generateRecommendationsStripsMarkdownFencesBeforeParsingAiResponse() throws Exception {
        ContinuityFinding finding = new ContinuityFinding();
        finding.setId(9L);
        finding.setTeamCode(TEAM_CODE);
        finding.setSeverity(ContinuityFinding.Severity.HIGH);
        finding.setDocTypeFrom(DocType.SRS);
        finding.setDocTypeTo(DocType.SDD);
        finding.setDescription("Missing SDD coverage");

        when(findingRepository.findByTeamCodeIgnoreCaseOrderByDetectedAtDescIdAsc(TEAM_CODE)).thenReturn(List.of(finding));
        when(openAiProvider.complete(anyString())).thenReturn(
                "```json\n[{\"findingId\":9,\"rootCause\":\"No design doc\",\"recommendation\":\"Add SDD\",\"priority\":\"HIGH\"}]\n```");
        when(recommendationRepository.save(any(DiagnosticRecommendation.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        List<DiagnosticRecommendation> recommendations = service.generateRecommendations(TEAM_CODE, "openai", null);

        assertEquals(1, recommendations.size());
        assertEquals("Add SDD", recommendations.get(0).getRecommendation());
    }

    @Test
    void getRecommendationsForTeamReturnsEmptyListWhenTeamCodeBlank() {
        assertTrue(service.getRecommendationsForTeam(" ").isEmpty());
        verifyNoInteractions(findingRepository);
    }

    @Test
    void getRecommendationsForTeamReturnsRecommendationsSortedNewestFirst() {
        ContinuityFinding finding = new ContinuityFinding();
        finding.setId(7L);
        finding.setTeamCode(TEAM_CODE);

        DiagnosticRecommendation older = new DiagnosticRecommendation();
        older.setId(1L);
        older.setFindingId(7L);
        older.setCreatedAt(LocalDateTime.now().minusHours(1));

        DiagnosticRecommendation newer = new DiagnosticRecommendation();
        newer.setId(2L);
        newer.setFindingId(7L);
        newer.setCreatedAt(LocalDateTime.now());

        when(findingRepository.findByTeamCodeIgnoreCaseOrderByDetectedAtDescIdAsc(TEAM_CODE)).thenReturn(List.of(finding));
        when(recommendationRepository.findByFindingIdIn(List.of(7L))).thenReturn(List.of(older, newer));

        List<DiagnosticRecommendation> result = service.getRecommendationsForTeam(TEAM_CODE);

        assertEquals(List.of(newer, older), result);
    }

    @Test
    void aDiagnosisFromAnOlderPromptIsRegenerated() throws Exception {
        ContinuityFinding finding = new ContinuityFinding();
        finding.setId(5L);
        finding.setTeamCode(TEAM_CODE);
        finding.setDescription("Missing SDD coverage");
        DiagnosticRecommendation old = new DiagnosticRecommendation();
        old.setFindingId(5L);
        old.setRecommendation("Add an SDD component.");

        when(findingRepository.findByTeamCodeIgnoreCaseOrderByDetectedAtDescIdAsc(TEAM_CODE)).thenReturn(List.of(finding));
        when(recommendationRepository.findByFindingIdIn(List.of(5L))).thenReturn(List.of(old));
        when(openAiProvider.complete(anyString())).thenReturn(
                "[{\"findingNumber\":1,\"rootCause\":\"UC-02 has no design.\",\"steps\":[\"1. Add a sequence diagram for UC-02 in the SDD.\",\"Link it to the goal on the Traceability Mapping page.\"],\"priority\":\"HIGH\"}]");
        when(recommendationRepository.save(any(DiagnosticRecommendation.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        List<DiagnosticRecommendation> recommendations = service.generateRecommendations(TEAM_CODE, "openai", null);

        verify(recommendationRepository).deleteByFindingId(5L);
        assertEquals(1, recommendations.size());
        assertEquals("UC-02 has no design.", recommendations.get(0).getRootCause());
        assertEquals("Add a sequence diagram for UC-02 in the SDD.\nLink it to the goal on the Traceability Mapping page.",
                recommendations.get(0).getRecommendation());
        assertEquals(DiagnosticRecommendationService.PROMPT_VERSION, recommendations.get(0).getPromptVersion());
    }

    @Test
    void theDiagnosisPromptIncludesTheGoalObjectivesAndMappedComponents() {
        com.ieee.evaluator.synctrace.model.SmartGoal general = new com.ieee.evaluator.synctrace.model.SmartGoal();
        general.setId(1L);
        general.setDescription("Detect continuity gaps between documents");
        com.ieee.evaluator.synctrace.model.SmartGoal specific = new com.ieee.evaluator.synctrace.model.SmartGoal();
        specific.setId(2L);
        specific.setDescription("Show each goal's analysis status in the matrix");
        com.ieee.evaluator.synctrace.model.TraceComponent useCase = new com.ieee.evaluator.synctrace.model.TraceComponent();
        useCase.setId(10L);
        useCase.setDocType(DocType.SRS);
        useCase.setCodeName("UC-07");
        useCase.setName("UC-07 Export Reports");
        useCase.setContent("The teacher exports the class report as PDF.");
        var cluster = new TraceabilityClusterService.GoalCluster(general, List.of(specific),
                java.util.Map.of(DocType.SRS, List.of(useCase)));
        ContinuityFinding finding = new ContinuityFinding();
        finding.setId(5L);
        finding.setGoalId(1L);
        finding.setCategory("UNRELATED_COMPONENT");
        finding.setComponents("UC-07");
        finding.setDescription("UC-07 is about exporting reports.");

        String prompt = service.buildDiagnosticPrompt(List.of(finding), java.util.Map.of(1L, cluster));

        assertTrue(prompt.contains("SMART goal: Detect continuity gaps between documents"));
        assertTrue(prompt.contains("- Show each goal's analysis status in the matrix"));
        assertTrue(!prompt.contains("Specific objective 1"));
        assertTrue(prompt.contains("UC-07"));
        assertTrue(prompt.contains("exports the class report as PDF"));
        assertTrue(prompt.contains("UNRELATED_COMPONENT"));
        assertTrue(prompt.contains("\"steps\""));
    }

    @Test
    void findingsAreBatchedByGoal() {
        List<ContinuityFinding> findings = new java.util.ArrayList<>();
        for (int i = 0; i < DiagnosticRecommendationService.FINDINGS_PER_CALL + 2; i++) {
            ContinuityFinding f = new ContinuityFinding();
            f.setId((long) i);
            f.setGoalId(i % 2 == 0 ? 1L : 2L);
            findings.add(f);
        }

        var batches = DiagnosticRecommendationService.batches(findings);

        assertEquals(2, batches.size());
        assertTrue(batches.get(0).stream().limit(5).allMatch(f -> f.getGoalId() == 1L));
    }

    @Test
    void theContextOnlyDescribesTheReachedStages() {
        String srsOnly = DiagnosticRecommendationService.traceabilityContext(java.util.EnumSet.of(DocType.PROPOSAL, DocType.SRS));
        assertTrue(srsOnly.contains("The stages this team has reached: Proposal → SRS (requirements)."), srsOnly);
        assertTrue(!srsOnly.contains("SRS → SDD"), srsOnly);
        assertTrue(!srsOnly.contains("Source Code page"), srsOnly);

        String withDesign = DiagnosticRecommendationService.traceabilityContext(java.util.EnumSet.of(DocType.SRS, DocType.SDD));
        assertTrue(withDesign.contains("SRS → SDD (design)"), withDesign);
        assertTrue(!withDesign.contains("STD test case"), withDesign);
    }

    @Test
    void checkingAndReRunStepsAreDroppedAndStepsAreCapped() throws Exception {
        ContinuityFinding finding = new ContinuityFinding();
        finding.setId(5L);
        finding.setTeamCode(TEAM_CODE);
        finding.setSeverity(ContinuityFinding.Severity.MEDIUM);
        finding.setDocTypeFrom(DocType.SRS);
        finding.setDocTypeTo(DocType.SDD);
        finding.setDescription("The wireframe WF-08 isn't carried forward: no UI design covers it.");

        when(findingRepository.findByTeamCodeIgnoreCaseOrderByDetectedAtDescIdAsc(TEAM_CODE)).thenReturn(List.of(finding));
        when(openAiProvider.complete(anyString())).thenReturn("""
            [{"findingNumber":1,"rootCause":"The page preview was never designed.","priority":"MEDIUM","steps":[
              "Add a new UI design of the page preview from WF-08.",
              "Make sure the new UI design matches WF-08.",
              "Link the new UI design to this SMART goal on the Traceability Mapping page.",
              "Link the new UI design to this SMART goal on the Traceability Mapping page.",
              "Add the highlight overlay to the UI design.",
              "Add pagination controls to the UI design.",
              "Re-run the analysis on the Traceability Results page."]}]""");
        when(recommendationRepository.save(any(DiagnosticRecommendation.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        DiagnosticRecommendation saved = service.generateRecommendations(TEAM_CODE, "openai", null).get(0);

        assertEquals("""
            Add a new UI design of the page preview from WF-08.
            Link the new UI design to this SMART goal on the Traceability Mapping page.
            Add the highlight overlay to the UI design.""", saved.getRecommendation());
    }

    @Test
    void thePromptAsksForAShortCauseAndOnlyFixingSteps() {
        ContinuityFinding finding = new ContinuityFinding();
        finding.setId(5L);
        String prompt = service.buildDiagnosticPrompt(List.of(finding));

        assertTrue(prompt.contains("never restate it"));
        assertTrue(prompt.contains("1 to 3 steps"));
        assertTrue(!prompt.contains("End with a step that re-runs the analysis"));
    }
}
