package com.enterprise.copilot.service;

import com.enterprise.copilot.service.ChatFeedbackService.Category;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
class ChatFeedbackServiceIT {
    @Container
    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0.45")
            .withDatabaseName("enterprise_copilot")
            .withInitScript("db/init.sql");

    private static JdbcTemplate jdbc;

    @BeforeAll
    static void prepareFeedbackSchema() {
        var dataSource = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        new ResourceDatabasePopulator(new ClassPathResource("db/chat-feedback.sql")).execute(dataSource);
        jdbc = new JdbcTemplate(dataSource);
    }

    @Test
    void onlyOwnerCanVoteAndOnlyTriageLabelsEnterTheRegressionExport() {
        UUID turn = UUID.randomUUID();
        String session = "feedback-test-" + turn;
        jdbc.update("""
                INSERT INTO chat_audit_log (user_id, session_id, user_message, assistant_reply)
                VALUES ('U1001', ?, '订单ORD-2026001的流量怎么统计？', '按 10GB 判断。')
                """, session);
        jdbc.update("""
                INSERT INTO chat_feedback_turn (turn_id, audit_id, mode)
                SELECT ?, id, 'stream' FROM chat_audit_log WHERE session_id = ?
                """, turn.toString(), session);
        var service = new ChatFeedbackService(jdbc, new ObjectMapper());

        assertThatThrownBy(() -> service.vote(turn, "U1002", false))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        service.vote(turn, "U1001", false);
        service.vote(turn, "U1001", false);
        assertThat(service.listBadcases(10)).singleElement().satisfies(row -> {
            assertThat(row.turnId()).isEqualTo(turn);
            assertThat(row.status()).isEqualTo("OPEN");
        });
        assertThatThrownBy(() -> service.triage(turn, "S1001", Category.POLICY_EVIDENCE,
                "订单ORD-2026001的流量怎么算？", List.of(), "统计口径缺失"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));

        String question = "云服务器退款的流量门槛是否计入内网传输？";
        service.triage(turn, "S1001", Category.POLICY_EVIDENCE, question, List.of(), "统计口径缺失");
        assertThat(service.badcase(turn).reviewerId()).isEqualTo("S1001");
        assertThat(service.badcase(turn).question()).contains("ORD-2026001");
        var regression = service.exportRegression(turn);
        assertThat(regression.id()).startsWith("FB-").doesNotContain(turn.toString());
        assertThat(regression.question()).isEqualTo(question);
        assertThat(regression.expectedClauseIds()).isEmpty();
        assertThatThrownBy(() -> service.vote(turn, "U1001", true))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
    }
}
