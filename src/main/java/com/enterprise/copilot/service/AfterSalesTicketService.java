package com.enterprise.copilot.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.copilot.entity.BizOrder;
import com.enterprise.copilot.entity.ServiceTicket;
import com.enterprise.copilot.mapper.BizOrderMapper;
import com.enterprise.copilot.mapper.ServiceTicketMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class AfterSalesTicketService {

    private static final ZoneId BUSINESS_TIME_ZONE = ZoneId.of("Asia/Shanghai");
    private static final int TICKET_NUMBER_ATTEMPTS = 8;
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9._:-]{1,128}");

    private final BizOrderMapper bizOrderMapper;
    private final ServiceTicketMapper serviceTicketMapper;
    private final KnowledgeBaseService knowledgeBaseService;
    private final JdbcTemplate jdbc;

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public String createTicket(String userId, String orderNo, String ticketType, String reason) {
        return submit(userId, orderNo, ticketType, reason, false).message();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public TicketResult createWorkflowTicket(String userId, String orderNo, String ticketType, String reason) {
        return submit(userId, orderNo, ticketType, reason, true);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public TicketResult createWorkflowTicket(String userId, String orderNo, String ticketType, String reason,
                                            String idempotencyKey) {
        if (idempotencyKey == null || !IDEMPOTENCY_KEY.matcher(idempotencyKey).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Idempotency-Key 格式无效");
        }
        byte[] user = userId.getBytes(StandardCharsets.UTF_8);
        byte[] key = idempotencyKey.getBytes(StandardCharsets.US_ASCII);
        String normalizedReason = reason.strip();
        byte[] hash = requestHash(orderNo, ticketType, normalizedReason);

        // The unique row serializes retries before they can enter the order-level transaction logic.
        jdbc.update("""
                INSERT INTO service_ticket_request (user_id, idempotency_key, request_hash)
                VALUES (?, ?, ?)
                ON DUPLICATE KEY UPDATE request_hash = service_ticket_request.request_hash
                """, user, key, hash);
        var stored = jdbc.queryForObject("""
                SELECT request_hash, ticket_no, response_status, response_message
                FROM service_ticket_request WHERE user_id = ? AND idempotency_key = ?
                FOR UPDATE
                """, (row, index) -> {
            String ticketNo = row.getString("ticket_no");
            TicketResult receipt = ticketNo == null ? null : new TicketResult(
                    TicketStatus.valueOf(row.getString("response_status")), ticketNo, row.getString("response_message"));
            return new StoredRequest(row.getBytes("request_hash"), receipt);
        }, user, key);
        if (!MessageDigest.isEqual(hash, stored.hash())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该 Idempotency-Key 已用于不同的建单请求");
        }
        if (stored.receipt() != null) {
            return stored.receipt();
        }

        TicketResult result = submit(userId, orderNo, ticketType, normalizedReason, true);
        if (result.ticketNo() == null) {
            jdbc.update("DELETE FROM service_ticket_request WHERE user_id = ? AND idempotency_key = ?", user, key);
        } else {
            jdbc.update("""
                    UPDATE service_ticket_request SET ticket_no = ?, response_status = ?, response_message = ?
                    WHERE user_id = ? AND idempotency_key = ?
                    """, result.ticketNo(), result.status().name(), result.message(), user, key);
        }
        return result;
    }

    private static byte[] requestHash(String orderNo, String ticketType, String reason) {
        String payload = orderNo.length() + ":" + orderNo + ticketType.length() + ":" + ticketType + reason;
        try {
            return MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private record StoredRequest(byte[] hash, TicketResult receipt) {
    }

    private TicketResult submit(String userId, String orderNo, String ticketType, String reason, boolean workflow) {
        // Serialize submissions for the same order across instances before reading open tickets.
        BizOrder order = bizOrderMapper.selectOne(Wrappers.<BizOrder>lambdaQuery()
                .eq(BizOrder::getOrderNo, orderNo)
                .last("FOR UPDATE"));
        if (order == null || !order.getUserId().equals(userId)) {
            return TicketResult.rejected("未找到该订单，或当前用户无权操作该订单。");
        }
        if ("REFUND".equals(ticketType) && "REFUNDED".equals(order.getStatus())) {
            return TicketResult.rejected("该订单已退款，无需重复申请。");
        }
        if (workflow) {
            var manualReview = knowledgeBaseService.workflowManualReview(order);
            if (manualReview.isPresent()) {
                return TicketResult.rejected(manualReview.get());
            }
        }

        ServiceTicket existing = serviceTicketMapper.selectOne(Wrappers.<ServiceTicket>lambdaQuery()
                .eq(ServiceTicket::getOrderNo, order.getOrderNo())
                .eq(ServiceTicket::getTicketType, ticketType)
                .eq(ServiceTicket::getStatus, "OPEN")
                .orderByAsc(ServiceTicket::getId)
                .last("LIMIT 1"));
        if (existing != null) {
            if (!userId.equals(existing.getUserId())) {
                return TicketResult.rejected("该订单有一条待核对工单，请联系人工客服。");
            }
            return new TicketResult(TicketStatus.EXISTING, existing.getTicketNo(),
                    "已有处理中的同类型工单，工单号：%s | 当前状态：待审核(OPEN)".formatted(existing.getTicketNo()));
        }

        var restriction = knowledgeBaseService.ticketRestriction(order, ticketType);
        if (restriction.isPresent()) {
            return TicketResult.rejected(restriction.get());
        }

        ServiceTicket ticket = new ServiceTicket();
        ticket.setOrderNo(order.getOrderNo());
        ticket.setUserId(userId);
        ticket.setTicketType(ticketType);
        ticket.setReason(reason);
        ticket.setStatus("OPEN");
        insertWithUniqueNumber(ticket);
        return new TicketResult(TicketStatus.CREATED, ticket.getTicketNo(),
                "售后工单已创建，工单号：%s | 关联订单：%s | 工单类型：%s | 当前状态：待审核(OPEN)".formatted(
                        ticket.getTicketNo(), order.getOrderNo(), ticketType));
    }

    public enum TicketStatus { CREATED, EXISTING, REJECTED }

    public record TicketResult(TicketStatus status, String ticketNo, String message) {
        private static TicketResult rejected(String reason) {
            return new TicketResult(TicketStatus.REJECTED, null, "创建工单失败：" + reason);
        }
    }

    private void insertWithUniqueNumber(ServiceTicket ticket) {
        String prefix = "TKT-" + LocalDate.now(BUSINESS_TIME_ZONE).format(DateTimeFormatter.BASIC_ISO_DATE) + "-";
        for (int attempt = 1; attempt <= TICKET_NUMBER_ATTEMPTS; attempt++) {
            ticket.setTicketNo(prefix + ThreadLocalRandom.current().nextInt(1000, 10000));
            try {
                serviceTicketMapper.insert(ticket);
                return;
            } catch (DuplicateKeyException collision) {
                if (attempt == TICKET_NUMBER_ATTEMPTS) {
                    throw collision;
                }
            }
        }
    }
}
