package com.enterprise.copilot.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class ChatFeedbackService {
    private static final Pattern CLAUSE_ID = Pattern.compile("[A-Z][A-Z0-9]*(?:-[A-Z0-9]+)+");
    private static final Pattern CUSTOMER_DETAILS = Pattern.compile(
            "(?i)(?:ORD|TKT)-[A-Z0-9-]+|(?<![A-Z0-9])[US]\\d{4,}(?![A-Z0-9])|[\\w.+-]+@[\\w.-]+\\.[a-z]{2,}|"
                    + "(?<!\\d)1[3-9]\\d{9}(?!\\d)|\\b[0-9]{17}[\\dX]\\b");
    private static final TypeReference<List<String>> CLAUSE_LIST = new TypeReference<>() {};
    private static final String TRIAGE_FIELDS = """
            f.turn_id, f.mode, f.reported_at, f.category, f.reviewer_id, f.reviewed_at,
            f.rationale, f.regression_question, f.expected_clause_ids
            """;

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public ChatFeedbackService(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public void vote(UUID turnId, String customer, boolean helpful) {
        String id = turnId.toString();
        int updated = jdbc.update("""
                UPDATE chat_feedback_turn f JOIN chat_audit_log a ON a.id = f.audit_id
                SET f.helpful = ?, f.reported_at = CURRENT_TIMESTAMP(3)
                WHERE f.turn_id = ? AND BINARY a.user_id = BINARY ? AND f.category IS NULL
                  AND (f.helpful IS NULL OR f.helpful <> ?)
                """, helpful, id, customer, helpful);
        if (updated != 0) {
            return;
        }
        List<Boolean> votes = jdbc.query("""
                SELECT f.helpful FROM chat_feedback_turn f JOIN chat_audit_log a ON a.id = f.audit_id
                WHERE f.turn_id = ? AND BINARY a.user_id = BINARY ?
                """, (rs, row) -> rs.getObject("helpful", Boolean.class), id, customer);
        if (votes.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "未找到可反馈的回复");
        }
        if (!Boolean.valueOf(helpful).equals(votes.getFirst())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该反馈已进入归因，无法修改");
        }
    }

    public List<BadcaseSummary> listBadcases(int limit) {
        return jdbc.query("""
                SELECT turn_id, mode, reported_at, category FROM chat_feedback_turn
                WHERE helpful = FALSE ORDER BY category IS NOT NULL, reported_at DESC, turn_id LIMIT ?
                """, (rs, row) -> summary(rs), limit);
    }

    public BadcaseDetail badcase(UUID turnId) {
        var cases = jdbc.query("""
                SELECT %s, a.user_message, a.assistant_reply, a.tools_invoked
                FROM chat_feedback_turn f JOIN chat_audit_log a ON a.id = f.audit_id
                WHERE f.turn_id = ? AND f.helpful = FALSE
                """.formatted(TRIAGE_FIELDS), (rs, row) -> {
            var info = summary(rs);
            return new BadcaseDetail(info.turnId(), info.mode(), info.reportedAt(), info.status(), info.category(),
                    rs.getString("user_message"), rs.getString("assistant_reply"), rs.getString("tools_invoked"),
                    rs.getString("reviewer_id"), rs.getObject("reviewed_at", LocalDateTime.class),
                    rs.getString("rationale"), rs.getString("regression_question"),
                    readClauses(rs.getString("expected_clause_ids")));
        }, turnId.toString());
        return cases.stream().findFirst().orElseThrow(ChatFeedbackService::badcaseNotFound);
    }

    public void triage(UUID turnId, String reviewer, Category category, String question,
                       List<String> expectedClauseIds, String rationale) {
        String note = rationale.strip();
        String regressionQuestion = question == null ? "" : question.strip();
        List<String> clauseIds = expectedClauseIds == null ? List.of() : expectedClauseIds;
        if (CUSTOMER_DETAILS.matcher(note).find() || CUSTOMER_DETAILS.matcher(regressionQuestion).find()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "归因和回归题请使用脱敏描述");
        }
        if (category.policy) {
            if (regressionQuestion.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "政策类归因需要填写改写后的回归问题");
            }
            if (clauseIds.stream().anyMatch(id -> id == null || !CLAUSE_ID.matcher(id).matches())
                    || clauseIds.stream().distinct().count() != clauseIds.size()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "预期条款 ID 格式无效或重复");
            }
        } else if (!regressionQuestion.isEmpty() || !clauseIds.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "回归题当前仅支持政策检索和证据问题");
        }
        int updated = jdbc.update("""
                UPDATE chat_feedback_turn
                SET category = ?, reviewer_id = ?, reviewed_at = CURRENT_TIMESTAMP(3), rationale = ?,
                    regression_question = ?, expected_clause_ids = ?
                WHERE turn_id = ? AND helpful = FALSE
                """, category.name(), reviewer, note, category.policy ? regressionQuestion : null,
                category.policy ? writeClauses(clauseIds) : null, turnId.toString());
        if (updated == 0) {
            badcase(turnId); // An identical retry may yield zero changed rows.
        }
    }

    public RegressionCase exportRegression(UUID turnId) {
        var detail = badcase(turnId);
        if (detail.regressionQuestion() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该反馈尚无可导出的政策回归题");
        }
        String caseId = UUID.nameUUIDFromBytes(("policy-regression:" + turnId).getBytes(StandardCharsets.UTF_8))
                .toString();
        return new RegressionCase("FB-" + caseId, "feedback", detail.regressionQuestion(),
                detail.expectedClauseIds(), detail.rationale());
    }

    private static BadcaseSummary summary(ResultSet rs) throws SQLException {
        String category = rs.getString("category");
        return new BadcaseSummary(UUID.fromString(rs.getString("turn_id")), rs.getString("mode"),
                rs.getObject("reported_at", LocalDateTime.class), category == null ? "OPEN" : "TRIAGED",
                category == null ? null : Category.valueOf(category));
    }

    private String writeClauses(List<String> clauseIds) {
        try {
            return json.writeValueAsString(clauseIds);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Unable to encode expected clause IDs", error);
        }
    }

    private List<String> readClauses(String source) {
        if (source == null) {
            return List.of();
        }
        try {
            return json.readValue(source, CLAUSE_LIST);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Unable to decode expected clause IDs", error);
        }
    }

    private static ResponseStatusException badcaseNotFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "未找到待归因的反馈");
    }

    public enum Category {
        POLICY_RETRIEVAL(true), POLICY_EVIDENCE(true), MODEL_RESPONSE(false), WORKFLOW(false), OTHER(false);

        private final boolean policy;

        Category(boolean policy) {
            this.policy = policy;
        }
    }

    public record BadcaseSummary(UUID turnId, String mode, LocalDateTime reportedAt, String status, Category category) {
    }

    public record BadcaseDetail(UUID turnId, String mode, LocalDateTime reportedAt, String status, Category category,
                                String question, String reply, String toolsInvoked, String reviewerId,
                                LocalDateTime reviewedAt, String rationale, String regressionQuestion,
                                List<String> expectedClauseIds) {
    }

    public record RegressionCase(String id, String slice, String question, List<String> expectedClauseIds,
                                 String rationale) {
    }
}
