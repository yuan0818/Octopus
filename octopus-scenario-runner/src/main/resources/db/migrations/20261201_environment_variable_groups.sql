-- Reusable variable groups; bindings are stored in existing context definition JSON.
CREATE TABLE IF NOT EXISTS business_variable_group (
    id VARCHAR(36) PRIMARY KEY,
    version BIGINT NOT NULL DEFAULT 0,
    workspace_id VARCHAR(200) NOT NULL,
    repository_key VARCHAR(1000) NOT NULL,
    name VARCHAR(120) NOT NULL,
    variables_encrypted LONGTEXT NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    INDEX idx_variable_group_workspace (workspace_id)
);
