package io.yuan.octopus.scenario.testing;
import org.springframework.data.jpa.repository.*;
import java.util.*;
public interface RepositoryAnalysisHistoryRepository extends JpaRepository<RepositoryAnalysisHistory,String> {
    // Locking scalar read bypasses both JPA entity caching and MySQL repeatable-read snapshots.
    @Query(value="select snapshot_encrypted from business_repository_analysis_history where id = :id for update",nativeQuery=true) Optional<String> snapshot(String id);
    interface Metadata { String getId(); String getScopeId(); boolean getCurrent(); String getSummaryEncrypted(); }
    @Query("select r.id as id,r.scopeId as scopeId,r.current as current,r.summaryEncrypted as summaryEncrypted from RepositoryAnalysisHistory r order by r.updatedAt desc,r.id desc") List<Metadata> metadata();
}
