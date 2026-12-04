package com.ieee.evaluator.synctrace.validation.repository;

import com.ieee.evaluator.synctrace.validation.model.GoalCoverageVersion;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface GoalCoverageVersionRepository extends JpaRepository<GoalCoverageVersion, Long> {
    List<GoalCoverageVersion> findByTeamIdIgnoreCaseOrderByVersionAscIdAsc(String teamId);

    Optional<GoalCoverageVersion> findTopByTeamIdIgnoreCaseOrderByVersionDescIdDesc(String teamId);

    /** The team's v1. */
    Optional<GoalCoverageVersion> findTopByTeamIdIgnoreCaseOrderByVersionAscIdAsc(String teamId);

    @Query("select distinct v.teamId from GoalCoverageVersion v")
    List<String> findTeamIds();
}
