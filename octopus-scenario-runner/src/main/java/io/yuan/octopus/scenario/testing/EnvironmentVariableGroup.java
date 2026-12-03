package io.yuan.octopus.scenario.testing;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "business_variable_group")
public class EnvironmentVariableGroup {
    @Id @Column(length = 36) public String id;
    @Version public Long version;
    @Column(name = "workspace_id", nullable = false, length = 200) public String workspaceId;
    @Column(name = "repository_key", nullable = false, length = 1000) public String repositoryKey;
    @Column(nullable = false, length = 120) public String name;
    @Column(name = "variables_encrypted", nullable = false, columnDefinition = "LONGTEXT") public String variablesEncrypted;
    @Column(name = "updated_at", nullable = false) public Instant updatedAt;
}
