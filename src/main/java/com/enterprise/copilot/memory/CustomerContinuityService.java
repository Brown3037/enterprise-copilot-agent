package com.enterprise.copilot.memory;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Optional;
import java.util.regex.Pattern;

@Slf4j
@Service
@RequiredArgsConstructor
public class CustomerContinuityService {

    private static final Pattern ENDING_PUNCTUATION = Pattern.compile("[。.!?]+$");
    private static final String NO_RECENT_TICKET = "最近 90 天没有查到你名下的售后工单。";

    private final JdbcTemplate jdbc;

    public Optional<String> resolve(String userId, String message) {
        String command = ENDING_PUNCTUATION.matcher(Normalizer.normalize(message.strip(), Normalizer.Form.NFKC))
                .replaceFirst("").strip();
        return switch (command) {
            case "以后请简短回答", "以后请简洁回答" -> Optional.of(saveStyle(userId, ReplyStyle.SHORT));
            case "以后请分步骤回答", "以后请按步骤回答" -> Optional.of(saveStyle(userId, ReplyStyle.STEPS));
            case "清除我的答复偏好" -> Optional.of(clearStyle(userId));
            case "查看我的售后画像" -> Optional.of("答复偏好：" + readStyle(userId).label + "。\n" + latestTicket(userId));
            case "上次工单进展", "上次工单进展怎么样", "查看我上次的工单", "上次的工单处理得怎么样了" ->
                    Optional.of(latestTicket(userId));
            default -> Optional.empty();
        };
    }

    public String replyFormatInstruction(String userId) {
        try {
            return readStyle(userId).instruction;
        } catch (DataAccessException error) {
            log.warn("答复偏好暂不可用，沿用默认格式 | 异常类型={}", error.getClass().getSimpleName());
            return "";
        }
    }

    private ReplyStyle readStyle(String userId) {
        return jdbc.query("SELECT reply_style FROM customer_service_profile WHERE user_id = ?",
                        (row, index) -> ReplyStyle.valueOf(row.getString("reply_style")), userKey(userId))
                .stream().findFirst().orElse(ReplyStyle.DEFAULT);
    }

    private String saveStyle(String userId, ReplyStyle style) {
        jdbc.update("""
                INSERT INTO customer_service_profile (user_id, reply_style) VALUES (?, ?)
                ON DUPLICATE KEY UPDATE reply_style = ?
                """, userKey(userId), style.name(), style.name());
        return "已记住你的售后答复偏好：" + style.label + "。";
    }

    private String clearStyle(String userId) {
        jdbc.update("DELETE FROM customer_service_profile WHERE user_id = ?", userKey(userId));
        return "已清除你的售后答复偏好。";
    }

    private String latestTicket(String userId) {
        return jdbc.query("""
                SELECT ticket.ticket_no, ticket.order_no, ticket.ticket_type, ticket.status
                FROM biz_order AS owned
                JOIN service_ticket AS ticket ON ticket.order_no = owned.order_no
                  AND BINARY ticket.user_id = BINARY owned.user_id
                WHERE owned.user_id = ? AND BINARY owned.user_id = BINARY ?
                  AND ticket.create_time >= CURRENT_TIMESTAMP - INTERVAL 90 DAY
                ORDER BY ticket.create_time DESC, ticket.id DESC
                LIMIT 1
                """, (row, index) -> new TicketMemory(row.getString("ticket_no"), row.getString("order_no"),
                        row.getString("ticket_type"), row.getString("status")), userId, userId)
                .stream().findFirst().map(TicketMemory::reply).orElse(NO_RECENT_TICKET);
    }

    private static byte[] userKey(String userId) {
        return userId.getBytes(StandardCharsets.UTF_8);
    }

    private enum ReplyStyle {
        DEFAULT("默认", ""),
        SHORT("简短回答", "先给结论，简要说明必须保留的业务条件。"),
        STEPS("分步骤回答", "如需要说明多项条件或后续操作，使用编号步骤。");

        private final String label;
        private final String instruction;

        ReplyStyle(String label, String instruction) {
            this.label = label;
            this.instruction = instruction;
        }
    }

    private record TicketMemory(String ticketNo, String orderNo, String type, String status) {
        private String reply() {
            String typeLabel = switch (type) {
                case "REFUND" -> "退款";
                case "EXCHANGE" -> "换货";
                case "COMPLAINT" -> "投诉";
                default -> "售后";
            };
            String statusLabel = switch (status) {
                case "OPEN" -> "待审核";
                case "APPROVED" -> "审核通过";
                case "REJECTED" -> "审核驳回";
                default -> "暂无法确认，请联系人工客服";
            };
            return "最近一张工单：%s；关联订单：%s；类型：%s；当前状态：%s。"
                    .formatted(ticketNo, orderNo, typeLabel, statusLabel);
        }
    }
}
