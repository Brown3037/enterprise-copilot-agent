package com.enterprise.copilot.notification;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class TicketNotificationService {

    private final JdbcTemplate jdbc;

    @Transactional
    public void store(TicketReviewedEvent event) {
        jdbc.update("""
                INSERT INTO service_notification (event_id, recipient_user_id, ticket_no, status, reason)
                VALUES (?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE event_id = service_notification.event_id
                """, event.eventId(), event.recipientUserId(), event.ticketNo(), event.status(), event.reason());
    }

    public List<InboxNotification> listForUser(String userId, int limit) {
        return jdbc.query("""
                SELECT event_id, ticket_no, status, reason, created_at
                FROM service_notification
                WHERE recipient_user_id = ?
                ORDER BY id DESC
                LIMIT ?
                """, (row, index) -> new InboxNotification(row.getString("event_id"), row.getString("ticket_no"),
                row.getString("status"), row.getString("reason"), row.getObject("created_at", LocalDateTime.class)),
                userId, limit);
    }

    public record InboxNotification(String eventId, String ticketNo, String status, String reason,
                                    LocalDateTime createdAt) {
    }
}
