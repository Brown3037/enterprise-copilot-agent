package com.enterprise.copilot.notification;

import java.util.UUID;

public record TicketReviewedEvent(String eventId, String ticketNo, String recipientUserId, String status, String reason) {

    public TicketReviewedEvent {
        if (eventId == null || eventId.length() != 36) {
            throw new IllegalArgumentException("工单通知事件 ID 无效");
        }
        UUID.fromString(eventId);
        if (!hasTextWithin(ticketNo, 32) || !hasTextWithin(recipientUserId, 32) || !hasTextWithin(reason, 255)
                || !("APPROVED".equals(status) || "REJECTED".equals(status))) {
            throw new IllegalArgumentException("工单通知事件字段无效");
        }
    }

    private static boolean hasTextWithin(String value, int maxLength) {
        return value != null && !value.isBlank() && value.length() <= maxLength;
    }
}
