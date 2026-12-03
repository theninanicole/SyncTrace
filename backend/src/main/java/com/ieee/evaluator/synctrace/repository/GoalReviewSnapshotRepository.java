package com.ieee.evaluator.synctrace.repository;

import com.ieee.evaluator.synctrace.model.GoalReviewSnapshot;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface GoalReviewSnapshotRepository extends JpaRepository<GoalReviewSnapshot, Long> {
    List<GoalReviewSnapshot> findByTeamCodeIgnoreCase(String teamCode);
}
