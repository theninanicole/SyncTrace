package com.ieee.evaluator.synctrace.validation.repository;

import com.ieee.evaluator.synctrace.validation.model.ReviewSession;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;

public interface ReviewSessionRepository extends JpaRepository<ReviewSession, Long> {
    List<ReviewSession> findByTeacherUserIdAndEndedAtIsNullOrderByIdAsc(String teacherUserId);

    List<ReviewSession> findByStartedAtGreaterThanEqualAndStartedAtLessThanOrderByStartedAtAscIdAsc(
        Instant from, Instant to);

    List<ReviewSession> findByTeamIdIgnoreCaseOrderByStartedAtAscIdAsc(String teamId);
}
