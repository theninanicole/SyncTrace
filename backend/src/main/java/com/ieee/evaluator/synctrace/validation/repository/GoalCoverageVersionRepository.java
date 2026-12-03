package com.ieee.evaluator.synctrace.validation.repository;

import com.ieee.evaluator.synctrace.validation.model.GoalCoverageVersion;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface GoalCoverageVersionRepository extends JpaRepository<GoalCoverageVersion, Long> {
    List<GoalCoverageVersion> findByTeamIdIgnoreCaseOrderByVersionAscIdAsc(String teamId);

    Optional<GoalCoverageVersion> findTopByTeamIdIgnoreCaseOrderByVersionDescIdDesc(String teamId);
}
