CREATE TABLE ticket_review_audit (
    event_id VARCHAR2(36 CHAR) PRIMARY KEY,
    ticket_no VARCHAR2(64 CHAR) NOT NULL,
    ticket_type VARCHAR2(32 CHAR) NOT NULL,
    decision VARCHAR2(16 CHAR) NOT NULL,
    reviewed_at TIMESTAMP(6) NOT NULL,
    review_duration_seconds NUMBER(19) NOT NULL,
    CONSTRAINT ck_audit_decision CHECK (decision IN ('APPROVED', 'REJECTED')),
    CONSTRAINT ck_audit_duration CHECK (review_duration_seconds >= 0)
);

CREATE INDEX idx_ticket_review_audit_at ON ticket_review_audit (reviewed_at);

CREATE TABLE audit_daily_report (
    report_date DATE PRIMARY KEY,
    reviewed_count NUMBER(19) NOT NULL,
    total_review_duration_seconds NUMBER(19) NOT NULL,
    refreshed_at TIMESTAMP(6) WITH TIME ZONE NOT NULL
);
