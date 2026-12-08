package com.enterprise.copilot.audit.report;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

interface TicketReviewAuditQueries extends Repository<TicketReviewAudit, String> {

    @Query("""
            SELECT audit.ticketType AS ticketType,
                   audit.decision AS decision,
                   COUNT(audit) AS reviewedCount,
                   SUM(audit.reviewDurationSeconds) AS totalReviewDurationSeconds
            FROM TicketReviewAudit audit
            WHERE audit.reviewedAt >= :start AND audit.reviewedAt < :end
            GROUP BY audit.ticketType, audit.decision
            ORDER BY audit.ticketType, audit.decision
            """)
    List<GroupTotals> groupByTypeAndDecision(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    interface GroupTotals {
        String getTicketType();

        String getDecision();

        long getReviewedCount();

        long getTotalReviewDurationSeconds();
    }
}
