package com.enterprise.copilot.audit.event;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

public record TicketReviewedAuditEvent(int schemaVersion, String eventId, String ticketNo, String ticketType,
                                      String decision, @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDateTime reviewedAt,
                                      long reviewDurationSeconds) {

    public TicketReviewedAuditEvent {
        if (schemaVersion != 1) {
            throw new IllegalArgumentException("Unsupported audit schema version");
        }
        if (eventId == null || !UUID.fromString(eventId).toString().equals(eventId)) {
            throw new IllegalArgumentException("Invalid event ID");
        }
        requireText(ticketNo, 64, "ticketNo");
        requireText(ticketType, 32, "ticketType");
        if (!"APPROVED".equals(decision) && !"REJECTED".equals(decision)) {
            throw new IllegalArgumentException("Invalid review decision");
        }
        if (reviewedAt == null || reviewDurationSeconds < 0) {
            throw new IllegalArgumentException("Invalid review time or duration");
        }
        reviewedAt = reviewedAt.truncatedTo(ChronoUnit.MICROS);
    }

    private static void requireText(String value, int maxLength, String field) {
        if (value == null || value.isBlank() || value.length() > maxLength) {
            throw new IllegalArgumentException("Invalid " + field);
        }
    }
}
