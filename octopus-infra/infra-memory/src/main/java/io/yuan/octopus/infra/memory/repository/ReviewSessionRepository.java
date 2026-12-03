package io.yuan.octopus.infra.memory.repository;

import io.yuan.octopus.infra.memory.model.ReviewSession;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

@Repository
public interface ReviewSessionRepository extends JpaRepository<ReviewSession, String> {

    List<ReviewSession> findByProjectIdOrderByCreatedAtDesc(String projectId);

    List<ReviewSession> findByProjectIdAndAnchorClassAndAnchorMethodOrderByCreatedAtDesc(
            String projectId, String anchorClass, String anchorMethod);

    Page<ReviewSession> findByProjectIdOrderByCreatedAtDesc(String projectId, Pageable pageable);

    Page<ReviewSession> findByProjectIdAndStatusOrderByCreatedAtDesc(String projectId, String status, Pageable pageable);

    @Query("SELECT rs FROM ReviewSession rs WHERE (:projectId IS NULL OR rs.projectId = :projectId) " +
           "AND (:status IS NULL OR rs.status = :status) " +
           "AND (:anchorClass IS NULL OR rs.anchorClass LIKE %:anchorClass% OR rs.anchorMethod LIKE %:anchorClass%) " +
           "AND (:startTime IS NULL OR rs.createdAt >= :startTime) " +
           "AND (:endTime IS NULL OR rs.createdAt <= :endTime) " +
           "AND (:commitId IS NULL OR rs.commitId = :commitId) " +
           "ORDER BY rs.createdAt DESC, rs.id DESC")
    Page<ReviewSession> findSessionsFiltered(
            @Param("projectId") String projectId,
            @Param("status") String status,
            @Param("anchorClass") String anchorClass,
            @Param("startTime") LocalDateTime startTime,
            @Param("endTime") LocalDateTime endTime,
            @Param("commitId") String commitId,
            Pageable pageable);

    List<ReviewSession> findByProjectIdAndAnchorClassOrderByCreatedAtDesc(String projectId, String anchorClass);

    List<ReviewSession> findByChangeReviewTaskIdOrderByCreatedAtAsc(Long changeReviewTaskId);

    /** Conditional status change; returns 0 when the session is not in one of the expected states. */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE ReviewSession rs SET rs.status = :to WHERE rs.id = :id AND rs.status IN :from")
    int transitionStatus(@Param("id") String id, @Param("from") Collection<String> from, @Param("to") String to);

    @Modifying(clearAutomatically = true)
    @Query("UPDATE ReviewSession rs SET rs.status = :to, rs.summary = :summary WHERE rs.id = :id AND rs.status IN :from")
    int transitionStatus(@Param("id") String id, @Param("from") Collection<String> from, @Param("to") String to,
                         @Param("summary") String summary);

    /** Asynchronous reviews created before this process started can no longer complete. */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE ReviewSession rs SET rs.status = 'FAILED', rs.summary = :summary "
            + "WHERE rs.status IN ('PENDING', 'IN_PROGRESS') AND rs.createdAt < :startedAt")
    int failInterrupted(@Param("summary") String summary, @Param("startedAt") LocalDateTime startedAt);
}
