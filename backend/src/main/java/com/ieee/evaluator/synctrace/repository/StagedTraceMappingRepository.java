package com.ieee.evaluator.synctrace.repository;

import com.ieee.evaluator.synctrace.model.StagedTraceMapping;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface StagedTraceMappingRepository extends JpaRepository<StagedTraceMapping, Long> {
    List<StagedTraceMapping> findByTeamCodeIgnoreCaseOrderByCreatedAtAscIdAsc(String teamCode);

    long countByTargetIdIn(List<Long> componentIds);

    long countBySourceIdInAndStageNot(List<Long> componentIds, String excludedStage);

    /** Component ids appear as targets in every stage, and as sources only where the source isn't a goal. */
    @Modifying
    @Query("DELETE FROM StagedTraceMapping m WHERE m.targetId = :componentId "
        + "OR (m.sourceId = :componentId AND m.stage <> 'PROPOSAL_SRS' "
        + "AND (m.sourceKind IS NULL OR m.sourceKind <> 'GOAL'))")
    void deleteComponentReferences(@Param("componentId") Long componentId);

    /** A goal is the source in PROPOSAL_SRS and in the goal-mapped stages (sourceKind GOAL). */
    @Modifying
    @Query("DELETE FROM StagedTraceMapping m WHERE m.sourceId = :goalId "
        + "AND (m.stage = 'PROPOSAL_SRS' OR m.sourceKind = 'GOAL')")
    void deleteGoalReferences(@Param("goalId") Long goalId);
}
