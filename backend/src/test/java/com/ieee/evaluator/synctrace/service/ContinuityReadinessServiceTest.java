package com.ieee.evaluator.synctrace.service;

import com.ieee.evaluator.synctrace.model.ContinuityFinding;
import com.ieee.evaluator.synctrace.model.GoalComponentMapping;
import com.ieee.evaluator.synctrace.model.SmartGoal;
import com.ieee.evaluator.synctrace.model.TraceComponent;
import com.ieee.evaluator.synctrace.model.TraceComponent.DocType;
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

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * Edge-case coverage for team readiness summary computation. Pure unit tests (no Spring context).
 */
@ExtendWith(MockitoExtension.class)
class ContinuityReadinessServiceTest {

    @Mock private SmartGoalRepository goalRepository;
    @Mock private GoalComponentMappingRepository mappingRepository;
    @Mock private TraceComponentRepository componentRepository;
    @Mock private ContinuityFindingRepository findingRepository;
    @Mock private DiagnosticRecommendationRepository recommendationRepository;
    @Mock private TeamComponentResolverService teamComponentResolver;

    private ContinuityReadinessService service;

    private static final String TEAM_CODE = "2026-SEM1-IT01-01";

    @BeforeEach
    void setUp() {
        TraceabilityClusterService clusterService = new TraceabilityClusterService(
                goalRepository, mappingRepository, componentRepository, teamComponentResolver);
        service = new ContinuityReadinessService(findingRepository, recommendationRepository, clusterService);
    }

    @Test
    void getTeamReadinessSummaryThrowsForBlankTeamCode() {
        assertThrows(IllegalArgumentException.class, () -> service.getTeamReadinessSummary(" "));
    }

    @Test
    void getTeamReadinessSummaryReturnsZeroedSummaryWhenTeamHasNoMappedGoals() {
        long goalId = 100L;
        SmartGoal goal = new SmartGoal();
        goal.setId(goalId);
        goal.setDescription("Unstarted Goal");
        goal.setTeamCode(TEAM_CODE);

        when(goalRepository.findByTeamCodeIgnoreCaseOrderByCreatedAtAscIdAsc(TEAM_CODE)).thenReturn(List.of(goal));
        when(findingRepository.findByTeamCodeIgnoreCaseOrderByDetectedAtDescIdAsc(TEAM_CODE)).thenReturn(List.of());

        Map<String, Object> summary = service.getTeamReadinessSummary(TEAM_CODE);

        assertEquals(1, summary.get("totalGoals"));
        assertEquals(0, summary.get("readyGoals"));
        assertEquals(0, summary.get("readinessScore"));
        assertEquals("NOT_STARTED", summary.get("status"));
    }

    @Test
    void getTeamReadinessSummaryMarksGoalReadyWhenAllDocTypesCoveredAndNoFindings() {
        long goalId = 1L;
        SmartGoal goal = new SmartGoal();
        goal.setId(goalId);
        goal.setDescription("Goal A");
        goal.setTeamCode(TEAM_CODE);

        when(goalRepository.findByTeamCodeIgnoreCaseOrderByCreatedAtAscIdAsc(TEAM_CODE)).thenReturn(List.of(goal));
        when(findingRepository.findByTeamCodeIgnoreCaseOrderByDetectedAtDescIdAsc(TEAM_CODE)).thenReturn(List.of());
        stubFullyCoveredGoal(goalId);

        Map<String, Object> summary = service.getTeamReadinessSummary(TEAM_CODE);

        assertEquals(1, summary.get("totalGoals"));
        assertEquals(1, summary.get("readyGoals"));
        assertEquals(100, summary.get("readinessScore"));
        // Every doc type is covered, but the SRS lacks an activity diagram and wireframe: not strictly ready.
        assertEquals("ON_TRACK", summary.get("status"));
        assertEquals(0, summary.get("strictReadyGoals"));
    }

    @Test
    void getTeamReadinessSummaryAveragesCoverageAcrossUnstartedGoals() {
        long coveredGoalId = 10L;
        long unstartedGoalId = 11L;

        SmartGoal coveredGoal = new SmartGoal();
        coveredGoal.setId(coveredGoalId);
        coveredGoal.setDescription("Covered goal");
        coveredGoal.setTeamCode(TEAM_CODE);

        SmartGoal unstartedGoal = new SmartGoal();
        unstartedGoal.setId(unstartedGoalId);
        unstartedGoal.setDescription("Unstarted goal");
        unstartedGoal.setTeamCode(TEAM_CODE);

        when(goalRepository.findByTeamCodeIgnoreCaseOrderByCreatedAtAscIdAsc(TEAM_CODE))
                .thenReturn(List.of(coveredGoal, unstartedGoal));
        when(findingRepository.findByTeamCodeIgnoreCaseOrderByDetectedAtDescIdAsc(TEAM_CODE)).thenReturn(List.of());
        stubFullyCoveredGoal(coveredGoalId);

        Map<String, Object> summary = service.getTeamReadinessSummary(TEAM_CODE);

        assertEquals(2, summary.get("totalGoals"));
        assertEquals(50, summary.get("averageCoveragePercent"));
        assertEquals(50, summary.get("readinessScore"));
    }

    @Test
    void getTeamReadinessSummaryFlagsMissingDocTypeForPartiallyCoveredGoal() {
        long goalId = 2L;
        SmartGoal goal = new SmartGoal();
        goal.setId(goalId);
        goal.setDescription("Goal B");
        goal.setTeamCode(TEAM_CODE);

        GoalComponentMapping mapping = new GoalComponentMapping();
        mapping.setGoalId(goalId);
        mapping.setComponentId(50L);

        TraceComponent srsComponent = new TraceComponent();
        srsComponent.setId(50L);
        srsComponent.setDocType(DocType.SRS);

        when(goalRepository.findByTeamCodeIgnoreCaseOrderByCreatedAtAscIdAsc(TEAM_CODE)).thenReturn(List.of(goal));
        when(findingRepository.findByTeamCodeIgnoreCaseOrderByDetectedAtDescIdAsc(TEAM_CODE)).thenReturn(List.of());
        when(mappingRepository.findByGoalIdIn(anyCollection())).thenReturn(List.of(mapping));
        when(componentRepository.findAllById(anyIterable())).thenReturn(List.of(srsComponent));
        when(teamComponentResolver.ownership(any(), any())).thenReturn(new TeamComponentResolverService.TeamOwnership(null, java.util.Map.of()));

        Map<String, Object> summary = service.getTeamReadinessSummary(TEAM_CODE);

        assertEquals(1, summary.get("totalGoals"));
        assertEquals(0, summary.get("readyGoals"));
        // 1 of 5 required doc types covered -> partial credit, not zeroed out entirely.
        assertEquals(20, summary.get("readinessScore"));
        assertEquals("BLOCKED", summary.get("status"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> goalSummaries = (List<Map<String, Object>>) summary.get("goalSummaries");
        @SuppressWarnings("unchecked")
        List<String> missingDocTypes = (List<String>) goalSummaries.get(0).get("missingDocTypes");
        assertTrue(missingDocTypes.contains("IMPLEMENTATION"));
    }

    @Test
    void getTeamReadinessSummaryReducesScoreProportionallyToFindingSeverity() {
        long goalId = 3L;
        SmartGoal goal = new SmartGoal();
        goal.setId(goalId);
        goal.setDescription("Goal C");
        goal.setTeamCode(TEAM_CODE);

        when(goalRepository.findByTeamCodeIgnoreCaseOrderByCreatedAtAscIdAsc(TEAM_CODE)).thenReturn(List.of(goal));
        stubFullyCoveredGoal(goalId);

        ContinuityFinding criticalFinding = new ContinuityFinding();
        criticalFinding.setId(500L);
        criticalFinding.setGoalId(goalId);
        criticalFinding.setSeverity(ContinuityFinding.Severity.CRITICAL);
        when(findingRepository.findByTeamCodeIgnoreCaseOrderByDetectedAtDescIdAsc(TEAM_CODE)).thenReturn(List.of(criticalFinding));

        Map<String, Object> summary = service.getTeamReadinessSummary(TEAM_CODE);

        // Full coverage (100) minus the CRITICAL penalty (8), not a full reset to 0.
        assertEquals(92, summary.get("readinessScore"));
        assertEquals(0, summary.get("readyGoals"));
        assertEquals("ON_TRACK", summary.get("status"));
    }

    @Test
    void dismissedGapsNoLongerCountAgainstReadiness() {
        long goalId = 4L;
        SmartGoal goal = new SmartGoal();
        goal.setId(goalId);
        goal.setDescription("Goal D");
        goal.setTeamCode(TEAM_CODE);

        when(goalRepository.findByTeamCodeIgnoreCaseOrderByCreatedAtAscIdAsc(TEAM_CODE)).thenReturn(List.of(goal));
        stubFullyCoveredGoal(goalId);

        ContinuityFinding dismissed = new ContinuityFinding();
        dismissed.setId(600L);
        dismissed.setGoalId(goalId);
        dismissed.setSeverity(ContinuityFinding.Severity.HIGH);
        ContinuityFinding confirmed = new ContinuityFinding();
        confirmed.setId(601L);
        confirmed.setGoalId(goalId);
        confirmed.setSeverity(ContinuityFinding.Severity.LOW);
        List<ContinuityFinding> findings = List.of(dismissed, confirmed);
        when(findingRepository.findByTeamCodeIgnoreCaseOrderByDetectedAtDescIdAsc(TEAM_CODE)).thenReturn(findings);

        com.ieee.evaluator.synctrace.validation.service.FindingReviewService reviews =
                org.mockito.Mockito.mock(com.ieee.evaluator.synctrace.validation.service.FindingReviewService.class);
        when(reviews.dismissedFindingIds(findings, TEAM_CODE)).thenReturn(java.util.Set.of(600L));
        service.setFindingReviewService(reviews);

        Map<String, Object> summary = service.getTeamReadinessSummary(TEAM_CODE);

        // Only the LOW (confirmed) gap is penalised: 100 - 1. The dismissed HIGH gap is ignored.
        assertEquals(99, summary.get("readinessScore"));
        assertEquals(1, summary.get("totalFindings"));
        assertEquals(1, summary.get("dismissedFindings"));
        assertEquals(0, summary.get("readyGoals"));

        // Once the remaining gap is dismissed too, the goal counts as ready.
        when(reviews.dismissedFindingIds(findings, TEAM_CODE)).thenReturn(java.util.Set.of(600L, 601L));
        Map<String, Object> allDismissed = service.getTeamReadinessSummary(TEAM_CODE);
        assertEquals(100, allDismissed.get("readinessScore"));
        assertEquals(0, allDismissed.get("totalFindings"));
        assertEquals(1, allDismissed.get("readyGoals"));
    }

    /** Wires one mapped component per required doc type, all resolved to {@link #TEAM_CODE}. */
    private void stubFullyCoveredGoal(long goalId) {
        stubFullyCoveredGoal(goalId, TEAM_CODE);
    }

    private void stubFullyCoveredGoal(long goalId, String teamCode) {
        Map<DocType, Long> componentIdsByDocType = Map.of(
                DocType.SRS, 10L,
                DocType.SDD, 11L,
                DocType.SPMP, 12L,
                DocType.STD, 13L,
                DocType.IMPLEMENTATION, 14L
        );

        List<GoalComponentMapping> mappings = componentIdsByDocType.values().stream()
                .map(componentId -> {
                    GoalComponentMapping mapping = new GoalComponentMapping();
                    mapping.setGoalId(goalId);
                    mapping.setComponentId(componentId);
                    return mapping;
                })
                .toList();

        List<TraceComponent> components = componentIdsByDocType.entrySet().stream()
                .map(entry -> {
                    TraceComponent component = new TraceComponent();
                    component.setId(entry.getValue());
                    component.setDocType(entry.getKey());
                    return component;
                })
                .toList();

        when(mappingRepository.findByGoalIdIn(anyCollection())).thenReturn(mappings);
        when(componentRepository.findAllById(anyIterable())).thenReturn(components);
        when(teamComponentResolver.ownership(any(), any())).thenReturn(new TeamComponentResolverService.TeamOwnership(null, java.util.Map.of()));
    }

    @Test
    void getTeamReadinessSummaryScoresGeneralGoalAndItsSpecificChildrenAsOneRow() {
        SmartGoal general = new SmartGoal();
        general.setId(20L);
        general.setDescription("General objective");
        general.setGoalKind(SmartGoal.GoalKind.GENERAL);
        general.setTeamCode(TEAM_CODE);

        SmartGoal specific = new SmartGoal();
        specific.setId(21L);
        specific.setDescription("Specific objective");
        specific.setGoalKind(SmartGoal.GoalKind.SPECIFIC);
        specific.setParentGoalId(20L);
        specific.setTeamCode(TEAM_CODE);

        // Lower-case team code, as it appears in the roster / URL.
        String lowerTeam = TEAM_CODE.toLowerCase();
        when(goalRepository.findByTeamCodeIgnoreCaseOrderByCreatedAtAscIdAsc(lowerTeam))
                .thenReturn(List.of(general, specific));
        when(findingRepository.findByTeamCodeIgnoreCaseOrderByDetectedAtDescIdAsc(lowerTeam)).thenReturn(List.of());
        stubFullyCoveredGoal(20L, lowerTeam);

        Map<String, Object> summary = service.getTeamReadinessSummary(lowerTeam);

        // Mappings live on the GENERAL goal only; the child must not count as an empty goal.
        assertEquals(1, summary.get("totalGoals"));
        assertEquals(100, summary.get("readinessScore"));
    }
}
