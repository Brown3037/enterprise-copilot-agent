package com.enterprise.copilot.audit;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.Duration;
import java.time.LocalDateTime;

public record TicketAuditEvent(int schemaVersion, String eventId, String ticketNo, String ticketType, String decision,
                               @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDateTime reviewedAt,
                               long reviewDurationSeconds) {
    public static TicketAuditEvent reviewed(String eventId, String ticketNo, String ticketType, String decision,
                                           LocalDateTime createdAt, LocalDateTime reviewedAt) {
        long duration = createdAt == null ? 0 : Math.max(0, Duration.between(createdAt, reviewedAt).getSeconds());
        return new TicketAuditEvent(1, eventId, ticketNo, ticketType, decision, reviewedAt, duration);
    }
}
