package com.ieee.evaluator.synctrace.validation.repository;

import com.ieee.evaluator.synctrace.validation.model.FindingReview;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface FindingReviewRepository extends JpaRepository<FindingReview, Long> {
    List<FindingReview> findByTeamIdIgnoreCaseOrderByDecidedAtAscIdAsc(String teamId);

    List<FindingReview> findByTeamIdIgnoreCaseAndFingerprintOrderByDecidedAtAscIdAsc(String teamId, String fingerprint);

    List<FindingReview> findAllByOrderByDecidedAtAscIdAsc();
}
