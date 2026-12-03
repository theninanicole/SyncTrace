package com.ieee.evaluator.repository;

import com.ieee.evaluator.model.EvaluationHistory;
import com.ieee.evaluator.model.EvaluationHistoryFileNameDTO;
import com.ieee.evaluator.model.EvaluationHistorySummaryDTO;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface EvaluationHistoryRepository extends JpaRepository<EvaluationHistory, Long> {

    // Only returns non-deleted records — includes version and evaluationResult
    @Query("SELECT new com.ieee.evaluator.model.EvaluationHistorySummaryDTO(" +
           "h.id, h.fileId, h.fileName, h.modelUsed, h.evaluatedAt, h.isSent, h.version, h.evaluationResult) " +
           "FROM EvaluationHistory h " +
           "WHERE h.isDeleted = false " +
           "AND (:fileId IS NULL OR h.fileId = :fileId) " +
           "ORDER BY h.evaluatedAt DESC")
    Page<EvaluationHistorySummaryDTO> findSummaries(@Param("fileId") String fileId, Pageable pageable);

    /**
     * Every non-deleted evaluation of one team's documents, newest first. Submissions carry the
     * team code in their file name (e.g. "[SRS] 2026-SEM1-IT01-01 …"), so callers no longer have
     * to page through every team's history to find their own.
     */
    @Query("SELECT new com.ieee.evaluator.model.EvaluationHistorySummaryDTO(" +
           "h.id, h.fileId, h.fileName, h.modelUsed, h.evaluatedAt, h.isSent, h.version, h.evaluationResult) " +
           "FROM EvaluationHistory h " +
           "WHERE h.isDeleted = false " +
           "AND LOWER(h.fileName) LIKE LOWER(CONCAT('%', :teamCode, '%')) " +
           "ORDER BY h.evaluatedAt DESC")
    List<EvaluationHistorySummaryDTO> findSummariesForTeam(@Param("teamCode") String teamCode);

    /** Drive file ids with at least one non-deleted evaluation, over all time. */
    @Query("SELECT DISTINCT h.fileId FROM EvaluationHistory h WHERE h.isDeleted = false AND h.fileId IS NOT NULL")
    List<String> findEvaluatedFileIds();

    default List<EvaluationHistorySummaryDTO> findAllSummaries() {
        return findSummaries(null, Pageable.unpaged()).getContent();
    }

    // Only returns non-deleted sent records for a given group code — includes version and evaluationResult
    @Query("SELECT new com.ieee.evaluator.model.EvaluationHistorySummaryDTO(" +
           "h.id, h.fileId, h.fileName, h.modelUsed, h.evaluatedAt, h.isSent, h.version, h.evaluationResult) " +
           "FROM EvaluationHistory h " +
           "WHERE h.isSent = true " +
           "AND h.isDeleted = false " +
           "AND LOWER(h.fileName) LIKE LOWER(CONCAT('%', :groupCode, '%')) " +
           "ORDER BY h.evaluatedAt DESC")
    List<EvaluationHistorySummaryDTO> findStudentSummaries(@Param("groupCode") String groupCode);

    List<EvaluationHistory> findByIsSentTrueAndFileNameContainingIgnoreCaseOrderByEvaluatedAtDesc(String groupCode);

    // Used in analyzeOnce() to get the previous evaluation for revision context
    Optional<EvaluationHistory> findTopByFileIdOrderByEvaluatedAtDesc(String fileId);

    // Used in persistHistory() to upsert instead of creating duplicates
    Optional<EvaluationHistory> findTopByFileIdAndModelUsedOrderByEvaluatedAtDesc(String fileId, String modelUsed);

    // Used in persistHistory() to compute the next version number
    @Query("SELECT COALESCE(MAX(h.version), 0) FROM EvaluationHistory h WHERE h.fileId = :fileId")
    int findMaxVersionByFileId(@Param("fileId") String fileId);

    // Includes soft-deleted records: components keep the team of the evaluation they came from
    @Query("SELECT new com.ieee.evaluator.model.EvaluationHistoryFileNameDTO(h.id, h.fileName) " +
           "FROM EvaluationHistory h " +
           "WHERE LOCATE(LOWER(:teamCode), LOWER(h.fileName)) > 0")
    List<EvaluationHistoryFileNameDTO> findFileNamesContaining(@Param("teamCode") String teamCode);

    // File names only (never the evaluation text), for resolving many components' teams at once
    @Query("SELECT new com.ieee.evaluator.model.EvaluationHistoryFileNameDTO(h.id, h.fileName) " +
           "FROM EvaluationHistory h WHERE h.id IN :ids")
    List<EvaluationHistoryFileNameDTO> findFileNamesByIdIn(@Param("ids") Collection<Long> ids);
}