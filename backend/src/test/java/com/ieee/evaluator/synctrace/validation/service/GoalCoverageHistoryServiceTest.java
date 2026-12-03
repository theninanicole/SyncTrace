package com.ieee.evaluator.synctrace.validation.service;

import com.ieee.evaluator.synctrace.model.ArtifactKind;
import com.ieee.evaluator.synctrace.model.SmartGoal;
import com.ieee.evaluator.synctrace.model.TraceComponent;
import com.ieee.evaluator.synctrace.model.TraceComponent.DocType;
import com.ieee.evaluator.synctrace.service.TraceabilityClusterService;
import com.ieee.evaluator.synctrace.service.TraceabilityClusterService.GoalCluster;
import com.ieee.evaluator.synctrace.validation.model.GoalCoverageVersion;
import com.ieee.evaluator.synctrace.validation.repository.GoalCoverageVersionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** T2 versions: one per Analyze run, numbered per team and labelled against the previous one. */
class GoalCoverageHistoryServiceTest {

    private static final Instant AT = Instant.parse("2026-12-03T01:00:00Z");

    private final GoalCoverageVersionRepository repository = mock(GoalCoverageVersionRepository.class);
    private final TraceabilityClusterService clusterService = mock(TraceabilityClusterService.class);
    private final GoalCoverageHistoryService service = new GoalCoverageHistoryService(repository, clusterService);
    private final List<GoalCoverageVersion> saved = new ArrayList<>();
    private List<GoalCluster> matrix = List.of();

    private static long nextComponentId = 1;

    /** A goal with every required component in each given stage. */
    private static GoalCluster row(long goalId, DocType... mapped) {
        Map<DocType, List<TraceComponent>> cells = new EnumMap<>(DocType.class);
        for (DocType docType : mapped) {
            Set<ArtifactKind> kinds = TraceabilityClusterService.requiredKinds(docType);
            cells.put(docType, kinds.isEmpty() ? List.of(component(null)) : kinds.stream().map(k -> component(k)).toList());
        }
        return cluster(goalId, cells);
    }

    private static GoalCluster cluster(long goalId, Map<DocType, List<TraceComponent>> cells) {
        SmartGoal goal = new SmartGoal();
        goal.setId(goalId);
        return new GoalCluster(goal, List.of(), cells);
    }

    private static TraceComponent component(ArtifactKind kind) {
        TraceComponent component = new TraceComponent();
        component.setId(nextComponentId++);
        component.setArtifactKind(kind);
        return component;
    }

    @BeforeEach
    void setUp() {
        when(clusterService.clustersForTeam(anyString())).thenAnswer(inv -> matrix);
        when(clusterService.establishedDocTypes(anyList())).thenAnswer(inv -> {
            Set<DocType> stages = EnumSet.noneOf(DocType.class);
            matrix.forEach(c -> stages.addAll(c.coveredDocTypes()));
            return stages;
        });
        when(repository.findTopByTeamIdIgnoreCaseOrderByVersionDescIdDesc(anyString()))
            .thenAnswer(inv -> saved.isEmpty() ? Optional.empty() : Optional.of(saved.get(saved.size() - 1)));
        when(repository.save(any())).thenAnswer(inv -> {
            saved.add(inv.getArgument(0));
            return inv.getArgument(0);
        });
    }

    @Test
    void eachAnalyzeRunSavesTheNextLabelledVersion() {
        matrix = List.of(row(1, DocType.SRS), row(2, DocType.SRS), row(3));
        GoalCoverageVersion v1 = service.record("TEAM-A", "run-1", AT);
        assertEquals(1, v1.getVersion());
        assertEquals("INITIAL", v1.getStatus());
        assertEquals(2, v1.getCoveredCells());
        assertEquals(3, v1.getTotalCells());
        assertEquals("SRS=2", v1.getStageCoverage());

        matrix = List.of(row(1, DocType.SRS), row(2, DocType.SRS), row(3, DocType.SRS));
        GoalCoverageVersion v2 = service.record("TEAM-A", "run-2", AT.plusSeconds(60));
        assertEquals(2, v2.getVersion());
        assertEquals("IMPROVED", v2.getStatus());

        // Starting SDD lowers the percentage but is not a step back.
        matrix = List.of(row(1, DocType.SRS, DocType.SDD), row(2, DocType.SRS), row(3, DocType.SRS));
        GoalCoverageVersion v3 = service.record("TEAM-A", "run-3", AT.plusSeconds(120));
        assertEquals("SAME", v3.getStatus());
        assertEquals("SRS=3;SDD=1", v3.getStageCoverage());

        matrix = List.of(row(1, DocType.SRS, DocType.SDD), row(2, DocType.SRS), row(3));
        assertEquals("WORSENED", service.record("TEAM-A", "run-4", AT.plusSeconds(180)).getStatus());
    }

    @Test
    void aStageCountsOnlyWhenTheGoalHasEveryRequiredComponent() {
        // G1 has its use case, activity diagram and wireframe; G2 only a use case.
        matrix = List.of(row(1, DocType.SRS),
            cluster(2, Map.of(DocType.SRS, List.of(component(ArtifactKind.USE_CASE)))));
        GoalCoverageVersion v1 = service.record("TEAM-A", "run-1", AT);
        assertEquals(1, v1.getCoveredCells());
        assertEquals(2, v1.getTotalCells());
        assertEquals(1, v1.getFullyCoveredGoals());
        assertEquals(1, v1.getPartialGoals(), "mapped but missing components is partial, not unmapped");
        assertEquals(0, v1.getUnmappedGoals());
        assertEquals("SRS=1", v1.getStageCoverage());
    }

    @Test
    void theMappingHashChangesOnlyWhenTheLinksChange() {
        GoalCluster g1 = row(1, DocType.SRS);
        matrix = List.of(g1);
        String first = service.record("TEAM-A", "run-1", AT).getMappingHash();
        assertNotNull(first);
        assertEquals(first, service.record("TEAM-A", "run-2", AT.plusSeconds(60)).getMappingHash(),
            "a rerun with the same links has the same hash");
        matrix = List.of(g1, row(2, DocType.SRS));
        assertNotEquals(first, service.record("TEAM-A", "run-3", AT.plusSeconds(120)).getMappingHash());
    }

    @Test
    void noVersionIsSavedBeforeAnyStageIsStarted() {
        matrix = List.of(row(1), row(2));
        assertNull(service.record("TEAM-A", "run-1", AT));
        verify(repository, never()).save(any());
    }
}
