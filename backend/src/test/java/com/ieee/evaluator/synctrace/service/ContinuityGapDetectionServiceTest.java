package com.ieee.evaluator.synctrace.service;

import com.ieee.evaluator.synctrace.model.ArtifactKind;
import com.ieee.evaluator.synctrace.model.ContinuityAnalysisRun;
import com.ieee.evaluator.synctrace.model.ContinuityFinding;
import com.ieee.evaluator.synctrace.model.GoalComponentMapping;
import com.ieee.evaluator.synctrace.model.SmartGoal;
import com.ieee.evaluator.synctrace.model.TraceComponent;
import com.ieee.evaluator.synctrace.model.TraceComponent.DocType;
import com.ieee.evaluator.synctrace.repository.ContinuityAnalysisRunRepository;
import com.ieee.evaluator.synctrace.repository.ContinuityFindingRepository;
import com.ieee.evaluator.synctrace.repository.DiagnosticRecommendationRepository;
import com.ieee.evaluator.synctrace.repository.GoalComponentMappingRepository;
import com.ieee.evaluator.synctrace.repository.SmartGoalRepository;
import com.ieee.evaluator.synctrace.repository.TraceComponentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Pure unit tests (no Spring context) so these run without a database or Google credentials.
 */
@ExtendWith(MockitoExtension.class)
class ContinuityGapDetectionServiceTest {

    @Mock private GoalComponentMappingRepository mappingRepository;
    @Mock private TraceComponentRepository componentRepository;
    @Mock private ContinuityFindingRepository findingRepository;
    @Mock private DiagnosticRecommendationRepository recommendationRepository;
    @Mock private ContinuityAnalysisRunRepository analysisRunRepository;
    @Mock private SmartGoalRepository goalRepository;
    @Mock private TeamComponentResolverService teamComponentResolver;

    private ContinuityGapDetectionService service;

    private static final String TEAM_CODE = "2026-SEM1-IT01-01";

    private final List<GoalComponentMapping> mappings = new ArrayList<>();
    private final List<TraceComponent> components = new ArrayList<>();

    @BeforeEach
    void setUp() {
        TraceabilityClusterService clusterService = new TraceabilityClusterService(
            goalRepository, mappingRepository, componentRepository, teamComponentResolver);
        service = new ContinuityGapDetectionService(
            findingRepository, recommendationRepository, analysisRunRepository, goalRepository, clusterService);

        lenient().when(mappingRepository.findByGoalIdIn(anyCollection())).thenReturn(mappings);
        lenient().when(componentRepository.findAllById(anyIterable())).thenReturn(components);
        lenient().when(teamComponentResolver.ownership(any(), any())).thenReturn(new TeamComponentResolverService.TeamOwnership(null, java.util.Map.of()));
        lenient().when(findingRepository.saveAll(anyList())).thenAnswer(invocation -> invocation.getArgument(0));
        lenient().when(analysisRunRepository.findByTeamCodeIgnoreCase(anyString())).thenReturn(Optional.empty());
    }

    @Test
    void detectGapsFlagsMissingSrsForGoalWithoutSrs() {
        SmartGoal goal = goal(1L, SmartGoal.GoalKind.GENERAL, null);
        stubTeamGoals(goal);
        map(goal, component(10L, DocType.SDD, null, "Login design"));

        List<ContinuityFinding> findings = service.detectGaps(TEAM_CODE, null);

        assertTrue(findings.stream().anyMatch(f ->
            f.getDocTypeTo() == DocType.SRS && f.getDescription().contains("no mapped use case diagram, activity diagram or wireframe")));
        // Missing SRS is reported once, not once per required SRS kind as well.
        assertEquals(1, findings.stream().filter(f -> f.getDocTypeTo() == DocType.SRS).count());
        findings.forEach(f -> assertEquals(TEAM_CODE, f.getTeamCode()));
        verify(analysisRunRepository).save(any(ContinuityAnalysisRun.class));
    }

    @Test
    void detectGapsReportsMissingCellForDocTypeTheTeamHasStartedMapping() {
        // Mirrors the screenshot: SPMP column is visible (another goal has SPMP) but this goal
        // has none, so the matrix shows "Missing" and the status must be Failed too.
        SmartGoal first = goal(1L, SmartGoal.GoalKind.GENERAL, null);
        SmartGoal second = goal(2L, SmartGoal.GoalKind.GENERAL, null);
        stubTeamGoals(first, second);
        mapFullSrs(first, 100L, "login");
        map(first, component(110L, DocType.SPMP, null, "login schedule"));
        mapFullSrs(second, 200L, "report");

        List<ContinuityFinding> findings = service.detectGaps(TEAM_CODE, null);

        assertTrue(findings.stream().anyMatch(f ->
            f.getGoalId().equals(2L) && f.getDocTypeTo() == DocType.SPMP));
        assertTrue(findings.stream().noneMatch(f -> f.getGoalId().equals(1L)));
        // SDD was never mapped by the team, so it is not yet a required column.
        assertTrue(findings.stream().noneMatch(f -> f.getDocTypeTo() == DocType.SDD));
    }

    @Test
    void detectGapsTreatsGeneralGoalAndSpecificChildrenAsOneRow() {
        SmartGoal general = goal(1L, SmartGoal.GoalKind.GENERAL, null);
        SmartGoal specific = goal(2L, SmartGoal.GoalKind.SPECIFIC, 1L);
        stubTeamGoals(general, specific);
        mapFullSrs(general, 100L, "login");

        List<ContinuityFinding> findings = service.detectGaps(TEAM_CODE, null);

        // The unmapped SPECIFIC child must not produce its own "no SRS" finding.
        assertTrue(findings.isEmpty(), () -> "unexpected findings: " + findings);
    }

    @Test
    void teamGoalWithNoMappedComponentsFailsInsteadOfBeingSkipped() {
        SmartGoal general = goal(1L, SmartGoal.GoalKind.GENERAL, null);
        SmartGoal specific = goal(2L, SmartGoal.GoalKind.SPECIFIC, 1L);
        stubTeamGoals(general, specific);

        List<ContinuityFinding> findings = service.detectGaps(TEAM_CODE, null);

        // One finding for the GENERAL goal's cluster; the SPECIFIC child isn't checked on its own.
        assertEquals(1, findings.size());
        assertEquals(1L, findings.get(0).getGoalId());
        assertEquals("SMART Goal has no mapped components.", findings.get(0).getDescription());
    }

    @Test
    void detectGapsIsDeterministicAcrossRuns() {
        SmartGoal first = goal(1L, SmartGoal.GoalKind.GENERAL, null);
        SmartGoal second = goal(2L, SmartGoal.GoalKind.GENERAL, null);
        stubTeamGoals(first, second);
        map(first, component(100L, DocType.SRS, ArtifactKind.USE_CASE, "login"));
        map(first, component(101L, DocType.SDD, null, "payment"));
        map(second, component(200L, DocType.SPMP, null, "schedule"));

        List<String> run1 = describe(service.detectGaps(TEAM_CODE, null));
        List<String> run2 = describe(service.detectGaps(TEAM_CODE, null));

        assertEquals(run1, run2);
        assertTrue(!run1.isEmpty());
    }

    @Test
    void detectGapsKeepsListedTeamCodeAndSourceCodeAlignmentFindings() {
        SmartGoal goal = goal(1L, SmartGoal.GoalKind.GENERAL, null);

        ContinuityFinding staleGoalFinding = new ContinuityFinding();
        staleGoalFinding.setId(90L);
        staleGoalFinding.setGoalId(1L);
        ContinuityFinding alignmentFinding = new ContinuityFinding();
        alignmentFinding.setId(91L);
        alignmentFinding.setGoalId(null);
        // Team code as listed in the class list (lower case here); stored findings from an
        // earlier run under a different case must still be found and replaced.
        String listedTeamCode = TEAM_CODE.toLowerCase();
        when(goalRepository.findByTeamCodeIgnoreCaseOrderByCreatedAtAscIdAsc(listedTeamCode)).thenReturn(List.of(goal));
        when(findingRepository.findByTeamCodeIgnoreCaseOrderByDetectedAtDescIdAsc(listedTeamCode))
            .thenReturn(List.of(staleGoalFinding, alignmentFinding));

        List<ContinuityFinding> findings = service.detectGaps("  " + listedTeamCode + " ", null);

        verify(recommendationRepository).deleteByFindingId(90L);
        verify(recommendationRepository, never()).deleteByFindingId(91L);
        verify(findingRepository).deleteAll(List.of(staleGoalFinding));
        // Kept exactly as listed (only trimmed) — no forced upper-casing.
        assertTrue(!findings.isEmpty());
        findings.forEach(f -> assertEquals(listedTeamCode, f.getTeamCode()));
    }

    @Test
    void detectGapsForSingleGoalOnlyReplacesThatGoalsFindings() {
        SmartGoal goal = goal(3L, SmartGoal.GoalKind.GENERAL, null);
        stubTeamGoals(goal);
        ContinuityFinding staleFinding = new ContinuityFinding();
        staleFinding.setId(99L);
        staleFinding.setTeamCode(TEAM_CODE);
        staleFinding.setGoalId(3L);
        when(findingRepository.findByGoalId(3L)).thenReturn(List.of(staleFinding));

        List<ContinuityFinding> findings = service.detectGaps(TEAM_CODE, 3L);

        verify(findingRepository).deleteAll(List.of(staleFinding));
        assertEquals(1, findings.size());
        assertEquals(3L, findings.get(0).getGoalId());
    }

    @Test
    void anUnchangedGapKeepsItsRecommendationWhenDetectedAgain() {
        SmartGoal goal = goal(3L, SmartGoal.GoalKind.GENERAL, null);
        stubTeamGoals(goal);
        ContinuityFinding previous = new ContinuityFinding();
        previous.setId(99L);
        previous.setTeamCode(TEAM_CODE);
        previous.setGoalId(3L);
        previous.setDocTypeFrom(DocType.PROPOSAL);
        previous.setDocTypeTo(DocType.SRS);
        previous.setDescription("SMART Goal has no mapped components.");
        previous.setCategory(TraceabilityClusterService.GapCategory.UNMAPPED_GOAL);
        com.ieee.evaluator.synctrace.model.DiagnosticRecommendation rec = new com.ieee.evaluator.synctrace.model.DiagnosticRecommendation();
        rec.setFindingId(99L);
        rec.setRootCause("This happened because nothing was mapped.");
        rec.setRecommendation("Map a use case to this goal.");
        rec.setPriority("HIGH");
        when(findingRepository.findByGoalId(3L)).thenReturn(List.of(previous));
        when(recommendationRepository.findByFindingIdIn(List.of(99L))).thenReturn(List.of(rec));
        when(findingRepository.saveAll(anyList())).thenAnswer(invocation -> {
            List<ContinuityFinding> saved = invocation.getArgument(0);
            saved.forEach(f -> f.setId(100L));
            return saved;
        });

        service.detectGaps(TEAM_CODE, 3L);

        org.mockito.ArgumentCaptor<List<com.ieee.evaluator.synctrace.model.DiagnosticRecommendation>> copies =
            org.mockito.ArgumentCaptor.forClass(List.class);
        verify(recommendationRepository).saveAll(copies.capture());
        assertEquals(1, copies.getValue().size());
        assertEquals(100L, copies.getValue().get(0).getFindingId());
        assertEquals("Map a use case to this goal.", copies.getValue().get(0).getRecommendation());
    }

    @Test
    void aiFindingsAreSavedWithCategoryAndComponentsAndUnreviewedGoalsCannotPass() {
        SmartGoal reviewed = goal(1, SmartGoal.GoalKind.GENERAL, null);
        SmartGoal notReviewed = goal(2, SmartGoal.GoalKind.GENERAL, null);
        stubTeamGoals(reviewed, notReviewed);
        mapFullSrs(reviewed, 100L, "login");
        mapFullSrs(notReviewed, 200L, "report");

        GoalGapReviewService review = mock(GoalGapReviewService.class);
        when(review.review(anyString(), anyList(), any(), any())).thenReturn(new GoalGapReviewService.Outcome(
            Map.of(1L, List.of(new GoalGapReviewService.AiGap(TraceabilityClusterService.GapCategory.CONTRADICTION,
                ContinuityFinding.Severity.HIGH, DocType.SRS, DocType.SRS, List.of("UC-01", "WF-01"),
                "UC-01 allows guests but WF-01 requires login."))),
            Set.of(2L), "OpenAI API key is not configured."));
        service.setGoalGapReviewService(review);

        ContinuityGapDetectionService.Result result = service.detect(TEAM_CODE, null, "session-1");

        ContinuityFinding contradiction = result.findings().stream()
            .filter(f -> TraceabilityClusterService.GapCategory.CONTRADICTION.equals(f.getCategory())).findFirst().orElseThrow();
        assertEquals(1L, contradiction.getGoalId());
        assertEquals("UC-01,WF-01", contradiction.getComponents());
        ContinuityFinding incomplete = result.findings().stream()
            .filter(f -> TraceabilityClusterService.GapCategory.REVIEW_INCOMPLETE.equals(f.getCategory())).findFirst().orElseThrow();
        assertEquals(2L, incomplete.getGoalId());
        assertEquals(1, result.reviewedGoals());
        assertEquals(1, result.reviewFailedGoals());
    }

    @Test
    void aGoalWithAnSddNeedsUiClassSequenceAndDataDesigns() {
        SmartGoal goal = goal(1L, SmartGoal.GoalKind.GENERAL, null);
        stubTeamGoals(goal);
        map(goal, component(10L, DocType.SRS, ArtifactKind.USE_CASE, "UC-01"));
        map(goal, component(11L, DocType.SRS, ArtifactKind.ACTIVITY, "AD-01"));
        map(goal, component(12L, DocType.SRS, ArtifactKind.WIREFRAME, "WF-01"));
        map(goal, component(20L, DocType.SDD, ArtifactKind.CLASS, "CD-01"));
        map(goal, component(21L, DocType.SDD, ArtifactKind.SEQUENCE, "SD-01"));

        List<String> missing = service.detectGaps(TEAM_CODE, null).stream()
            .filter(f -> "MISSING_COMPONENT".equals(f.getCategory()))
            .map(ContinuityFinding::getDescription).toList();

        assertEquals(List.of("SMART Goal has no mapped UI design.", "SMART Goal has no mapped ERD/data design."), missing);
    }

    private void stubTeamGoals(SmartGoal... goals) {
        when(goalRepository.findByTeamCodeIgnoreCaseOrderByCreatedAtAscIdAsc(TEAM_CODE)).thenReturn(List.of(goals));
    }

    private SmartGoal goal(long id, SmartGoal.GoalKind kind, Long parentId) {
        SmartGoal goal = new SmartGoal();
        goal.setId(id);
        goal.setDescription("Goal " + id);
        goal.setGoalKind(kind);
        goal.setParentGoalId(parentId);
        goal.setTeamCode(TEAM_CODE);
        goal.setCreatedAt(LocalDateTime.of(2026, 1, 1, 0, 0).plusMinutes(id));
        return goal;
    }

    private TraceComponent component(long id, DocType docType, ArtifactKind kind, String name) {
        TraceComponent component = new TraceComponent();
        component.setId(id);
        component.setDocType(docType);
        component.setArtifactKind(kind);
        component.setName(name);
        return component;
    }

    private void map(SmartGoal goal, TraceComponent component) {
        GoalComponentMapping mapping = new GoalComponentMapping();
        mapping.setId((long) mappings.size() + 1);
        mapping.setGoalId(goal.getId());
        mapping.setComponentId(component.getId());
        mappings.add(mapping);
        components.add(component);
    }

    private void mapFullSrs(SmartGoal goal, long firstId, String topic) {
        map(goal, component(firstId, DocType.SRS, ArtifactKind.USE_CASE, topic + " use case"));
        map(goal, component(firstId + 1, DocType.SRS, ArtifactKind.ACTIVITY, topic + " activity"));
        map(goal, component(firstId + 2, DocType.SRS, ArtifactKind.WIREFRAME, topic + " wireframe"));
    }

    private static List<String> describe(List<ContinuityFinding> findings) {
        return findings.stream()
            .map(f -> f.getGoalId() + "|" + f.getDocTypeFrom() + "|" + f.getDocTypeTo() + "|" + f.getDescription())
            .toList();
    }
}
