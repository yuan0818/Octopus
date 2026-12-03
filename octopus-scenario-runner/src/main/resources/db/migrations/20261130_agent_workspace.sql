-- Additive: existing chats, flows, tasks and memories remain in their owning stores.
CREATE TABLE IF NOT EXISTS agent_workspace_session (
  id VARCHAR(36) PRIMARY KEY,
  revision BIGINT NOT NULL DEFAULT 0,
  archived BOOLEAN NOT NULL DEFAULT FALSE,
  state VARCHAR(24) NOT NULL,
  updated_at VARCHAR(40) NOT NULL,
  payload LONGTEXT NOT NULL,
  INDEX idx_agent_session_history (archived, updated_at),
  INDEX idx_agent_session_pending (state, archived)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE TABLE IF NOT EXISTS agent_workspace_memory (
  id VARCHAR(36) PRIMARY KEY,
  scope_hash VARCHAR(64) NOT NULL,
  state VARCHAR(24) NOT NULL,
  created_at VARCHAR(40) NOT NULL,
  payload LONGTEXT NOT NULL,
  INDEX idx_agent_memory_scope (scope_hash, state, created_at)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
