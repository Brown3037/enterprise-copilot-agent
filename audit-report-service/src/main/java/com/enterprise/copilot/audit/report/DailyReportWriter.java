package com.enterprise.copilot.audit.report;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Date;
import java.time.LocalDate;

@Service
public class DailyReportWriter {

    private static final String MERGE_REPORT = """
            MERGE INTO audit_daily_report target
            USING (
                SELECT CAST(? AS DATE) report_date, COUNT(*) reviewed_count,
                       COALESCE(SUM(review_duration_seconds), 0) total_duration
                FROM ticket_review_audit
                WHERE reviewed_at >= ? AND reviewed_at < ?
            ) incoming
            ON (target.report_date = incoming.report_date)
            WHEN MATCHED THEN UPDATE SET target.reviewed_count = incoming.reviewed_count,
                target.total_review_duration_seconds = incoming.total_duration, target.refreshed_at = SYSTIMESTAMP
                WHERE incoming.reviewed_count >= target.reviewed_count
            WHEN NOT MATCHED THEN INSERT (report_date, reviewed_count, total_review_duration_seconds, refreshed_at)
                VALUES (incoming.report_date, incoming.reviewed_count, incoming.total_duration, SYSTIMESTAMP)
            """;

    private final JdbcTemplate jdbc;

    DailyReportWriter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public void refresh(LocalDate reportDate) {
        try {
            merge(reportDate);
        } catch (DuplicateKeyException concurrentInsert) {
            // Oracle can detect a same-day insert race after another writer commits.
            merge(reportDate);
        }
    }

    private void merge(LocalDate reportDate) {
        jdbc.update(MERGE_REPORT, Date.valueOf(reportDate), reportDate.atStartOfDay(),
                reportDate.plusDays(1).atStartOfDay());
    }
}
