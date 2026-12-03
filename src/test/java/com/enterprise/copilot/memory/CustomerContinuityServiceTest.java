package com.enterprise.copilot.memory;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class CustomerContinuityServiceTest {

    private static final byte[] USER_KEY = "U1001".getBytes(StandardCharsets.UTF_8);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final CustomerContinuityService continuity = new CustomerContinuityService(jdbc);

    @ParameterizedTest
    @ValueSource(strings = {
            "以后请简短回答。顺便提交退款申请。",
            "如果我说以后请简短回答，会发生什么？",
            "请解释“上次工单进展”是什么意思。",
            "上次工单进展，然后转人工。",
            "订单 ORD-2026003 什么时候能退款？"
    })
    void instructionsEmbeddedInNormalRequestsDoNotReadOrWriteMemory(String message) {
        assertThat(continuity.resolve("U1001", message)).isEmpty();
        verifyNoInteractions(jdbc);
    }

    @Test
    void persistsAndClearsOnlyTheExplicitFormattingPreference() {
        assertThat(continuity.resolve("U1001", "以后请分步骤回答！"))
                .contains("已记住你的售后答复偏好：分步骤回答。");
        verify(jdbc).update(contains("INSERT INTO customer_service_profile"), eq(USER_KEY), eq("STEPS"), eq("STEPS"));

        assertThat(continuity.resolve("U1001", "清除我的答复偏好"))
                .contains("已清除你的售后答复偏好。");
        verify(jdbc).update(contains("DELETE FROM customer_service_profile"), eq(USER_KEY));
    }

    @Test
    void answersFromCurrentOwnOrderAndTicketStatus() throws Exception {
        ResultSet row = mock(ResultSet.class);
        when(row.getString("ticket_no")).thenReturn("TKT-20261203-3141");
        when(row.getString("order_no")).thenReturn("ORD-2026001");
        when(row.getString("ticket_type")).thenReturn("REFUND");
        when(row.getString("status")).thenReturn("APPROVED");
        when(jdbc.query(contains("INTERVAL 90 DAY"), ArgumentMatchers.<RowMapper<Object>>any(), eq("U1001"), eq("U1001")))
                .thenAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)));

        assertThat(continuity.resolve("U1001", "上次工单进展？")).contains(
                "最近一张工单：TKT-20261203-3141；关联订单：ORD-2026001；类型：退款；当前状态：审核通过。");
        assertThat(continuity.resolve("U1002", "上次工单进展")).contains("最近 90 天没有查到你名下的售后工单。");
    }
}
