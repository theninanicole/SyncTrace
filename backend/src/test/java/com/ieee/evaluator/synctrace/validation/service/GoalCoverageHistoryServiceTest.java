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
        when(repository.findTopByTeamIdIgnoreCaseOrderByVersionAscIdAsc(anyString()))
            .thenAnswer(inv -> saved.isEmpty() ? Optional.empty() : Optional.of(saved.get(0)));
        when(repository.findByTeamIdIgnoreCaseOrderByVersionAscIdAsc(anyString())).thenAnswer(inv -> List.copyOf(saved));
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

    // ── "Finish correction" (v2) ────────────────────────────────────────────

    /** A goal with every SRS kind and the SDD kinds given (all four = SDD covered). */
    private static GoalCluster srsSdd(long goalId, boolean sddComplete) {
        Map<DocType, List<TraceComponent>> cells = new EnumMap<>(DocType.class);
        cells.put(DocType.SRS, TraceabilityClusterService.requiredKinds(DocType.SRS).stream().map(k -> component(k)).toList());
        cells.put(DocType.SDD, sddComplete
            ? TraceabilityClusterService.requiredKinds(DocType.SDD).stream().map(k -> component(k)).toList()
            : List.of(component(ArtifactKind.CLASS)));
        return cluster(goalId, cells);
    }

    private static GoalCluster withStd(GoalCluster row) {
        Map<DocType, List<TraceComponent>> cells = new EnumMap<>(row.componentsByDocType());
        cells.put(DocType.STD, List.of(component(null)));
        return new GoalCluster(row.primary(), List.of(), cells);
    }

    @Test
    void v2IsTheLatestAnalyzeRunAfterTheMappingChanged() {
        // v1: 4 goals, SRS + SDD started, 6 of 8 goal-stage pairs covered = 75 %.
        matrix = List.of(srsSdd(1, true), srsSdd(2, true), srsSdd(3, false), srsSdd(4, false));
        GoalCoverageVersion v1 = service.record("TEAM-A", "run-1", AT);
        assertEquals(6, v1.getCoveredCells());
        assertEquals(8, v1.getTotalCells());
        assertEquals(75.0, v1.coverage().pct());
        assertEquals(MeasurableTargetsCalculator.PENDING_CORRECTION, service.correction("TEAM-A").state());

        // The team fixes every SDD and runs Analyze again: that run is v2, 8 of 8 pairs = 100 %.
        matrix = List.of(srsSdd(1, true), srsSdd(2, true), srsSdd(3, true), srsSdd(4, true));
        GoalCoverageVersion corrected = service.record("TEAM-A", "run-2", AT.plusSeconds(600));
        var correction = service.correction("TEAM-A");
        assertSame(corrected, correction.v2());
        assertEquals(1.0, correction.v2Ratio());
        assertEquals(4, corrected.getGoalsCompleteOnV1Stages());
        assertEquals(8, corrected.getCoveredCellsOnV1Stages());
        assertEquals(100.0, correction.v2OnV1StagesPct());

        // Also starting STD with 2 of 4 goals: the newest run replaces v2. 10 of 12 pairs = 83.3 %;
        // on v1's stages still 75 % → 100 %.
        matrix = List.of(withStd(srsSdd(1, true)), withStd(srsSdd(2, true)), srsSdd(3, true), srsSdd(4, true));
        GoalCoverageVersion withStd = service.record("TEAM-A", "run-3", AT.plusSeconds(1200));
        assertEquals(10, withStd.getCoveredCells());
        assertEquals(12, withStd.getTotalCells());
        assertEquals(4, withStd.getGoalsCompleteOnV1Stages());
        assertEquals(8, withStd.getCoveredCellsOnV1Stages());
        correction = service.correction("TEAM-A");
        assertSame(withStd, correction.v2());
        assertEquals(75.0, correction.v1Pct());
        assertEquals(10.0 / 12, correction.v2Ratio(), 1e-9);
        assertEquals(100.0, correction.v2OnV1StagesPct());
    }

    @Test
    void aRerunWithV1sLinksIsNotACorrection() {
        matrix = List.of(row(1, DocType.SRS), cluster(2, Map.of(DocType.SRS, List.of(component(ArtifactKind.USE_CASE)))));
        GoalCoverageVersion v1 = service.record("TEAM-A", "run-1", AT);
        service.record("TEAM-A", "run-2", AT.plusSeconds(60));

        var correction = service.correction("TEAM-A");
        assertSame(v1, correction.v1());
        assertNull(correction.v2(), "same links as v1: still pending correction");
        assertEquals(MeasurableTargetsCalculator.PENDING_CORRECTION, correction.state());
    }

    @Test
    void theNewestChangedRunCountsEvenAfterARerunWithV1sLinks() {
        GoalCluster g1 = row(1, DocType.SRS);
        GoalCluster partial = cluster(2, Map.of(DocType.SRS, List.of(component(ArtifactKind.USE_CASE))));
        matrix = List.of(g1, partial);
        service.record("TEAM-A", "run-1", AT);
        matrix = List.of(g1, row(2, DocType.SRS));
        GoalCoverageVersion corrected = service.record("TEAM-A", "run-2", AT.plusSeconds(60));
        // Back to v1's links: this run is not a correction, so the earlier changed run stays v2.
        matrix = List.of(g1, partial);
        service.record("TEAM-A", "run-3", AT.plusSeconds(120));

        assertSame(corrected, service.correction("TEAM-A").v2());
    }

    @Test
    void noVersionsMeansNotStarted() {
        var correction = service.correction("TEAM-A");
        assertNull(correction.v1());
        assertNull(correction.v2());
        assertEquals(MeasurableTargetsCalculator.NOT_STARTED, correction.state());
    }
}
