package com.enterprise.copilot.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.enterprise.copilot.audit.TicketAuditEvent;
import com.enterprise.copilot.audit.TicketAuditOutbox;
import com.enterprise.copilot.entity.ServiceTicket;
import com.enterprise.copilot.mapper.ServiceTicketMapper;
import com.enterprise.copilot.notification.TicketNotificationOutbox;
import com.enterprise.copilot.notification.TicketReviewedEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class TicketReviewService {

    private static final String OPEN = "OPEN";

    private final ServiceTicketMapper tickets;
    private final JdbcTemplate jdbc;
    private final TicketNotificationOutbox outbox;
    private final ObjectProvider<TicketAuditOutbox> auditOutbox;

    public List<PendingTicket> listPending(int limit) {
        return tickets.selectPage(Page.of(1, limit, false), Wrappers.<ServiceTicket>lambdaQuery()
                        .eq(ServiceTicket::getStatus, OPEN)
                        .orderByAsc(ServiceTicket::getCreateTime)
                        .orderByAsc(ServiceTicket::getId))
                .getRecords().stream()
                .map(ticket -> new PendingTicket(ticket.getTicketNo(), ticket.getOrderNo(), ticket.getUserId(),
                        ticket.getTicketType(), ticket.getReason(), ticket.getStatus(), ticket.getCreateTime()))
                .toList();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReviewReceipt review(String ticketNo, String reviewerId, Decision decision, String reason) {
        ServiceTicket ticket = tickets.selectOne(Wrappers.<ServiceTicket>lambdaQuery()
                .eq(ServiceTicket::getTicketNo, ticketNo)
                .last("FOR UPDATE"));
        if (ticket == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "工单不存在");
        }
        if (!OPEN.equals(ticket.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "只有待审核工单可以审核");
        }

        String status = decision.name();
        String reviewReason = reason.strip();
        var reviewedAt = jdbc.queryForObject("SELECT CURRENT_TIMESTAMP(6)", LocalDateTime.class);
        tickets.update(Wrappers.<ServiceTicket>lambdaUpdate()
                .set(ServiceTicket::getStatus, status)
                .set(ServiceTicket::getUpdateTime, reviewedAt)
                .eq(ServiceTicket::getId, ticket.getId()));
        jdbc.update("""
                INSERT INTO ticket_review (ticket_no, reviewer_id, decision, reason, reviewed_at)
                VALUES (?, ?, ?, ?, ?)
                """, ticket.getTicketNo(), reviewerId, status, reviewReason, reviewedAt);
        String eventId = UUID.randomUUID().toString();
        outbox.enqueue(new TicketReviewedEvent(eventId, ticket.getTicketNo(),
                ticket.getUserId(), status, reviewReason));
        auditOutbox.ifAvailable(audit -> audit.enqueue(TicketAuditEvent.reviewed(eventId, ticket.getTicketNo(),
                ticket.getTicketType(), status, ticket.getCreateTime(), reviewedAt)));
        return new ReviewReceipt(ticket.getTicketNo(), status, reviewerId, reviewReason, reviewedAt);
    }

    public enum Decision { APPROVED, REJECTED }

    public record PendingTicket(String ticketNo, String orderNo, String userId, String ticketType, String reason,
                                String status, LocalDateTime createdAt) {
    }

    public record ReviewReceipt(String ticketNo, String status, String reviewerId, String reason,
                                LocalDateTime reviewedAt) {
    }
}
