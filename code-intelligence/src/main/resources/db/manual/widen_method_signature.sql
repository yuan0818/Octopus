-- Preserve full method signatures while keeping MySQL's utf8mb4 index within
-- the 3072-byte InnoDB key limit. Apply once to existing databases before
-- starting code-intelligence with the TEXT mapping. No values are truncated.
ALTER TABLE method_info
    DROP INDEX idx_method_signature,
    MODIFY method_signature TEXT NULL,
    ADD INDEX idx_method_signature (method_signature(750));

-- Fresh databases already use TEXT via the entity mapping. If the prefix index
-- is absent, create it separately:
-- CREATE INDEX idx_method_signature ON method_info (method_signature(750));
