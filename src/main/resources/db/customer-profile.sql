CREATE TABLE IF NOT EXISTS customer_service_profile (
    user_id VARBINARY(128) NOT NULL PRIMARY KEY,
    reply_style VARCHAR(16) NOT NULL,
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    CONSTRAINT chk_customer_reply_style CHECK (reply_style IN ('SHORT', 'STEPS'))
) ENGINE=InnoDB COMMENT='用户明确设置的售后答复格式';
