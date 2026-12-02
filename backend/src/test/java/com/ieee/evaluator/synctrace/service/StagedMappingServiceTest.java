package com.ieee.evaluator.synctrace.service;

import com.ieee.evaluator.synctrace.model.GoalComponentMapping;
import com.ieee.evaluator.synctrace.model.SmartGoal;
import com.ieee.evaluator.synctrace.model.StagedTraceMapping;
import com.ieee.evaluator.synctrace.model.TraceComponent;
import com.ieee.evaluator.synctrace.repository.GoalComponentMappingRepository;
import com.ieee.evaluator.synctrace.repository.SmartGoalRepository;
import com.ieee.evaluator.synctrace.repository.StagedTraceMappingRepository;
import com.ieee.evaluator.synctrace.repository.TraceComponentRepository;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class StagedMappingServiceTest {

    private static StagedTraceMapping link(String stage, long source, long target) {
        StagedTraceMapping m = new StagedTraceMapping();
        m.setTeamCode("TEAM");
        m.setStage(stage);
        m.setSourceId(source);
        m.setTargetId(target);
        return m;
    }

    @Test
    void derivesGoalLinksThroughTheWholeChain() {
        // goal 1 → UC 10 → class 20 → file 30
        List<StagedTraceMapping> chain = List.of(
            link("PROPOSAL_SRS", 1, 10),
            link("SRS_SDD", 10, 20),
            link("SDD_IMPLEMENTATION", 20, 30));

        Set<List<Long>> links = StagedMappingService.deriveGoalLinks(chain, Set.of(1L));

        assertEquals(Set.of(List.of(1L, 10L), List.of(1L, 20L), List.of(1L, 30L)), links);
    }

    @Test
    void ignoresBranchesNotRootedInTheTeamsGoals() {
        List<StagedTraceMapping> chain = List.of(
            link("PROPOSAL_SRS", 99, 10),   // goal from another team
            link("SRS_SDD", 11, 20));       // UC 11 was never mapped from a goal

        assertTrue(StagedMappingService.deriveGoalLinks(chain, Set.of(1L)).isEmpty());
    }

    @Test
    void saveRemovesEveryLinkTheWorkspaceNoLongerHas() {
        StagedTraceMappingRepository stagedRepository = mock(StagedTraceMappingRepository.class);
        GoalComponentMappingRepository mappingRepository = mock(GoalComponentMappingRepository.class);
        SmartGoalRepository goalRepository = mock(SmartGoalRepository.class);
        SmartGoalService goalService = mock(SmartGoalService.class);
        ContinuityAnalysisResetService analysisReset = mock(ContinuityAnalysisResetService.class);
        StagedMappingService service = new StagedMappingService(stagedRepository, mappingRepository,
            goalRepository, mock(TraceComponentRepository.class), goalService, null, analysisReset);

        SmartGoal goal = new SmartGoal();
        goal.setId(1L);
        when(goalRepository.findByTeamCodeIgnoreCaseOrderByCreatedAtAscIdAsc("TEAM")).thenReturn(List.of(goal));
        // The workspace now maps goal 1 only to UC 10.
        when(stagedRepository.findByTeamCodeIgnoreCaseOrderByCreatedAtAscIdAsc("TEAM"))
            .thenReturn(List.of(link("PROPOSAL_SRS", 1, 10)));

        GoalComponentMapping kept = new GoalComponentMapping();
        kept.setGoalId(1L);
        kept.setComponentId(10L);
        GoalComponentMapping savedBeforeSharing = new GoalComponentMapping();
        savedBeforeSharing.setGoalId(1L);
        savedBeforeSharing.setComponentId(11L);
        when(mappingRepository.findByGoalIdIn(any())).thenReturn(List.of(kept, savedBeforeSharing));

        StagedMappingService.SyncResult result = service.sync("TEAM");

        verify(mappingRepository).delete(savedBeforeSharing);
        verify(mappingRepository, never()).delete(kept);
        verify(goalService, never()).addGoalComponents(any(), any());
        assertEquals(1, result.removed());
        assertEquals(0, result.added());
        verify(analysisReset).resetTeam("TEAM");
        assertTrue(result.analysisCleared());
    }

    @Test
    void syncCarriesAiOriginIntoGoalComponentMapping() {
        StagedTraceMappingRepository stagedRepository = mock(StagedTraceMappingRepository.class);
        GoalComponentMappingRepository mappingRepository = mock(GoalComponentMappingRepository.class);
        SmartGoalRepository goalRepository = mock(SmartGoalRepository.class);
        SmartGoalService goalService = mock(SmartGoalService.class);
        ContinuityAnalysisResetService analysisReset = mock(ContinuityAnalysisResetService.class);
        StagedMappingService service = new StagedMappingService(stagedRepository, mappingRepository,
            goalRepository, mock(TraceComponentRepository.class), goalService, null, analysisReset);
        SmartGoal goal = new SmartGoal();
        goal.setId(1L);
        when(goalRepository.findByTeamCodeIgnoreCaseOrderByCreatedAtAscIdAsc("TEAM")).thenReturn(List.of(goal));
        StagedTraceMapping mapping = link("PROPOSAL_SRS", 1, 10);
        mapping.setOrigin(StagedTraceMapping.Origin.AI_ACCEPTED);
        when(stagedRepository.findByTeamCodeIgnoreCaseOrderByCreatedAtAscIdAsc("TEAM"))
            .thenReturn(List.of(mapping));
        when(mappingRepository.findByGoalIdIn(any())).thenReturn(List.of());

        service.sync("TEAM");

        verify(goalService).addGoalComponents(1L, List.of(10L),
            GoalComponentMapping.MappingSource.AI_ACCEPTED);
    }

    @Test
    void genericAddDefaultsToManualOrigin() {
        StagedTraceMappingRepository stagedRepository = mock(StagedTraceMappingRepository.class);
        TraceComponentRepository componentRepository = mock(TraceComponentRepository.class);
        SmartGoalRepository goalRepository = mock(SmartGoalRepository.class);
        StagedMappingService service = new StagedMappingService(stagedRepository,
            mock(GoalComponentMappingRepository.class), goalRepository,
            componentRepository, mock(SmartGoalService.class), null,
            mock(ContinuityAnalysisResetService.class));
        when(stagedRepository.findByTeamCodeIgnoreCaseOrderByCreatedAtAscIdAsc("TEAM"))
            .thenReturn(List.of());
        TraceComponent target = new TraceComponent();
        target.setDocType(TraceComponent.DocType.SDD);
        when(componentRepository.findById(20L)).thenReturn(java.util.Optional.of(target));
        when(stagedRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        // SRS → SDD is mapped per SMART Goal: the source (10) is a goal of this team.
        com.ieee.evaluator.synctrace.model.SmartGoal goal = new com.ieee.evaluator.synctrace.model.SmartGoal();
        goal.setId(10L);
        goal.setTeamCode("TEAM");
        when(goalRepository.findById(10L)).thenReturn(java.util.Optional.of(goal));

        List<StagedTraceMapping> rows = service.add("TEAM",
            List.of(new StagedMappingService.NewMapping("SRS_SDD", 10L, 20L)), "user", false);

        assertEquals(StagedTraceMapping.Origin.MANUAL, rows.get(0).getOrigin());
        assertEquals(StagedTraceMapping.SOURCE_GOAL, rows.get(0).getSourceKind());
    }

    @Test
    void codeTracesBackToTheGoalThroughAGoalMappedDesign() {
        StagedTraceMapping goalToDesign = link("SRS_SDD", 1, 20);
        goalToDesign.setSourceKind(StagedTraceMapping.SOURCE_GOAL);
        List<StagedTraceMapping> chain = List.of(
            link("PROPOSAL_SRS", 1, 10),
            goalToDesign,
            link("SDD_IMPLEMENTATION", 20, 30));

        Set<List<Long>> links = StagedMappingService.deriveGoalLinks(chain, Set.of(1L));

        assertEquals(Set.of(List.of(1L, 10L), List.of(1L, 20L), List.of(1L, 30L)), links);
    }

    @Test
    void legacySrsComponentLinksAreConvertedToGoalLinks() {
        StagedTraceMappingRepository stagedRepository = mock(StagedTraceMappingRepository.class);
        StagedMappingService service = new StagedMappingService(stagedRepository,
            mock(GoalComponentMappingRepository.class), mock(SmartGoalRepository.class),
            mock(TraceComponentRepository.class), mock(SmartGoalService.class), null,
            mock(ContinuityAnalysisResetService.class));
        StagedTraceMapping legacy = link("SRS_SDD", 10, 20);   // UC 10 → SD 20, saved the old way
        StagedTraceMapping orphan = link("SRS_STD", 11, 40);   // UC 11 belongs to no goal
        when(stagedRepository.findAll()).thenReturn(List.of(
            link("PROPOSAL_SRS", 1, 10), link("PROPOSAL_SRS", 2, 10), legacy, orphan));

        assertEquals(2, service.convertLegacyGoalStageLinks());

        org.mockito.ArgumentCaptor<StagedTraceMapping> saved = org.mockito.ArgumentCaptor.forClass(StagedTraceMapping.class);
        org.mockito.Mockito.verify(stagedRepository, org.mockito.Mockito.times(2)).save(saved.capture());
        assertEquals(Set.of(1L, 2L), saved.getAllValues().stream().map(StagedTraceMapping::getSourceId)
            .collect(java.util.stream.Collectors.toSet()));
        assertTrue(saved.getAllValues().stream().allMatch(m -> m.getTargetId() == 20L
            && StagedTraceMapping.SOURCE_GOAL.equals(m.getSourceKind())));
        org.mockito.Mockito.verify(stagedRepository).deleteAll(List.of(legacy, orphan));
    }
}
