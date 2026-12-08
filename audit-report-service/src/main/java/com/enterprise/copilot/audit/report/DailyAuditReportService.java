package com.enterprise.copilot.audit.report;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

@Service
class DailyAuditReportService {

    private final TicketReviewAuditQueries audits;
    private final JdbcTemplate jdbc;

    DailyAuditReportService(TicketReviewAuditQueries audits, JdbcTemplate jdbc) {
        this.audits = audits;
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    DailyReport summarize(LocalDate date) {
        List<Group> groups = audits.groupByTypeAndDecision(date.atStartOfDay(), date.plusDays(1).atStartOfDay())
                .stream()
                .map(totals -> new Group(totals.getTicketType(), totals.getDecision(), totals.getReviewedCount(),
                        totals.getTotalReviewDurationSeconds(),
                        average(totals.getTotalReviewDurationSeconds(), totals.getReviewedCount())))
                .toList();
        long reviewed = groups.stream().mapToLong(Group::reviewedCount).sum();
        long duration = groups.stream().mapToLong(Group::totalReviewDurationSeconds).sum();
        var snapshotTime = jdbc.query("SELECT refreshed_at FROM audit_daily_report WHERE report_date = ?",
                        (row, index) -> row.getObject("refreshed_at", OffsetDateTime.class), Date.valueOf(date))
                .stream().findFirst().orElse(null);
        return new DailyReport(date, reviewed, duration, average(duration, reviewed), groups, snapshotTime);
    }

    private static BigDecimal average(long duration, long reviewed) {
        return reviewed == 0 ? null :
                BigDecimal.valueOf(duration).divide(BigDecimal.valueOf(reviewed), 2, RoundingMode.HALF_UP);
    }

    record DailyReport(LocalDate date, long totalReviewed, long totalReviewDurationSeconds,
                       BigDecimal averageReviewDurationSeconds, List<Group> groups, OffsetDateTime snapshotRefreshedAt) {
    }

    record Group(String ticketType, String decision, long reviewedCount, long totalReviewDurationSeconds,
                 BigDecimal averageReviewDurationSeconds) {
    }
}
