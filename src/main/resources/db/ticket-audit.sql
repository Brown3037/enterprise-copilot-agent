CREATE TABLE IF NOT EXISTS ticket_audit_outbox (
    event_id CHAR(36) NOT NULL PRIMARY KEY,
    ticket_no VARCHAR(32) NOT NULL UNIQUE,
    payload JSON NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    next_attempt_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    publish_attempts INT NOT NULL DEFAULT 0,
    published_at DATETIME(6) NULL,
    INDEX idx_ticket_audit_outbox_ready (published_at, next_attempt_at, created_at)
) ENGINE=InnoDB COMMENT='Kafka 工单审核事件发布记录';
