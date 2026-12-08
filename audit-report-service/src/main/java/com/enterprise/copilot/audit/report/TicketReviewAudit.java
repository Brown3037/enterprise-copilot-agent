package com.enterprise.copilot.audit.report;

import com.enterprise.copilot.audit.event.TicketReviewedAuditEvent;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

@Entity
@Table(name = "ticket_review_audit")
class TicketReviewAudit {

    @Id
    @Column(length = 36)
    private String eventId;

    @Column(nullable = false, length = 64)
    private String ticketNo;

    @Column(nullable = false, length = 32)
    private String ticketType;

    @Column(nullable = false, length = 16)
    private String decision;

    @Column(nullable = false)
    private LocalDateTime reviewedAt;

    @Column(nullable = false)
    private long reviewDurationSeconds;

    protected TicketReviewAudit() {
    }

    TicketReviewAudit(TicketReviewedAuditEvent event) {
        eventId = event.eventId();
        ticketNo = event.ticketNo();
        ticketType = event.ticketType();
        decision = event.decision();
        reviewedAt = event.reviewedAt();
        reviewDurationSeconds = event.reviewDurationSeconds();
    }

    boolean matches(TicketReviewedAuditEvent event) {
        return ticketNo.equals(event.ticketNo()) && ticketType.equals(event.ticketType())
                && decision.equals(event.decision()) && reviewedAt.equals(event.reviewedAt())
                && reviewDurationSeconds == event.reviewDurationSeconds();
    }
}
