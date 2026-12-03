package io.yuan.octopus.scenario.testing;

import java.util.*;
import org.springframework.data.jpa.repository.*;
import jakarta.persistence.LockModeType;

public interface EnvironmentVariableGroupRepository extends JpaRepository<EnvironmentVariableGroup, String> {
    List<EnvironmentVariableGroup> findByWorkspaceIdOrderByNameAsc(String workspaceId);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select g from EnvironmentVariableGroup g where g.id = :id")
    Optional<EnvironmentVariableGroup> lockById(String id);
}
