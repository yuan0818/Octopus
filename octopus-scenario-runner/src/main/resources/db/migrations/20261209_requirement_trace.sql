-- Versioned requirements and their API links. Existing installations apply once.
CREATE TABLE IF NOT EXISTS business_requirement_head (
  id VARCHAR(64) PRIMARY KEY,
  repository_hash VARCHAR(64) NOT NULL,
  revision INT NOT NULL,
  INDEX idx_requirement_repository (repository_hash)
);
CREATE TABLE IF NOT EXISTS business_requirement_version (
  requirement_id VARCHAR(64) NOT NULL,
  revision INT NOT NULL,
  payload LONGTEXT NOT NULL,
  PRIMARY KEY (requirement_id, revision)
);
