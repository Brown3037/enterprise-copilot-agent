CREATE TABLE IF NOT EXISTS chat_feedback_turn (
    turn_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    audit_id BIGINT NOT NULL UNIQUE,
    mode VARCHAR(20) NOT NULL,
    helpful BOOLEAN,
    reported_at DATETIME(3),
    category VARCHAR(24),
    reviewer_id VARCHAR(32),
    reviewed_at DATETIME(3),
    rationale VARCHAR(500),
    regression_question VARCHAR(500),
    expected_clause_ids JSON,
    INDEX idx_feedback_pending (helpful, category, reported_at),
    CONSTRAINT fk_feedback_audit FOREIGN KEY (audit_id) REFERENCES chat_audit_log(id) ON DELETE CASCADE
) ENGINE=InnoDB;
