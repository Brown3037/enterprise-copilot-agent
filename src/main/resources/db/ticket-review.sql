CREATE TABLE IF NOT EXISTS ticket_review (
    ticket_no VARCHAR(32) NOT NULL PRIMARY KEY,
    reviewer_id VARCHAR(32) NOT NULL,
    decision VARCHAR(20) NOT NULL,
    reason VARCHAR(255) NOT NULL,
    reviewed_at DATETIME(6) NOT NULL,
    CONSTRAINT chk_ticket_review_decision CHECK (decision IN ('APPROVED', 'REJECTED'))
) ENGINE=InnoDB COMMENT='售后工单审核记录';

CREATE TABLE IF NOT EXISTS ticket_notification_outbox (
    event_id CHAR(36) NOT NULL PRIMARY KEY,
    ticket_no VARCHAR(32) NOT NULL UNIQUE,
    payload JSON NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    next_attempt_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    publish_attempts INT NOT NULL DEFAULT 0,
    published_at DATETIME(6) NULL,
    INDEX idx_ticket_outbox_ready (published_at, next_attempt_at, created_at)
) ENGINE=InnoDB COMMENT='待确认发布的工单审核事件';

CREATE TABLE IF NOT EXISTS service_notification (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    event_id CHAR(36) NOT NULL UNIQUE,
    recipient_user_id VARCHAR(32) NOT NULL,
    ticket_no VARCHAR(32) NOT NULL,
    status VARCHAR(20) NOT NULL,
    reason VARCHAR(255) NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    INDEX idx_notification_recipient_latest (recipient_user_id, id)
) ENGINE=InnoDB COMMENT='客户站内工单通知';

CREATE TABLE IF NOT EXISTS service_ticket_request (
    user_id VARBINARY(128) NOT NULL,
    idempotency_key VARBINARY(128) NOT NULL,
    request_hash BINARY(32) NOT NULL,
    ticket_no VARCHAR(32),
    response_status VARCHAR(20),
    response_message VARCHAR(512),
    PRIMARY KEY (user_id, idempotency_key)
) ENGINE=InnoDB COMMENT='售后工单请求幂等回执';
