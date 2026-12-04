package com.ieee.evaluator.synctrace.validation.repository;

import com.ieee.evaluator.synctrace.validation.model.OverviewSession;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface OverviewSessionRepository extends JpaRepository<OverviewSession, Long> {
    Optional<OverviewSession> findFirstByTeacherUserIdAndClientSessionIdOrderByIdDesc(
        String teacherUserId, String clientSessionId);

    List<OverviewSession> findByStartedAtGreaterThanEqualAndStartedAtLessThanOrderByStartedAtAscIdAsc(
        Instant from, Instant to);
}
