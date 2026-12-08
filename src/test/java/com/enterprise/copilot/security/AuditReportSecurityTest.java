package com.enterprise.copilot.security;

import com.enterprise.copilot.common.GlobalExceptionHandler;
import com.enterprise.copilot.controller.AuditReportController;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = AuditReportController.class)
@ContextConfiguration(classes = {SpringSecurityConfig.class, AuditReportController.class, GlobalExceptionHandler.class})
class AuditReportSecurityTest {
    private static final String PATH = "/api/admin/audit/reports/daily";
    private static final HttpServer REPORTER = startReporter();

    @Autowired
    private MockMvc mvc;

    @DynamicPropertySource
    static void configureReporter(DynamicPropertyRegistry registry) {
        registry.add("copilot.audit.report.base-url", () -> "http://127.0.0.1:" + REPORTER.getAddress().getPort());
    }

    @AfterAll
    static void stopReporter() {
        REPORTER.stop(0);
    }

    @Test
    void onlySupportMayReadTheDailyReport() throws Exception {
        mvc.perform(get(PATH).param("date", "2026-12-08")).andExpect(status().isUnauthorized());
        mvc.perform(get(PATH).param("date", "2026-12-08").with(user("U1001").roles("CUSTOMER")))
                .andExpect(status().isForbidden());
        mvc.perform(get(PATH).param("date", "2026-12-08").with(user("S1001").roles("SUPPORT")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.date").value("2026-12-08"))
                .andExpect(jsonPath("$.data.totalReviewed").value(2));
    }

    @Test
    void rejectsInvalidDatesAndTranslatesUpstreamFailure() throws Exception {
        mvc.perform(get(PATH).param("date", "2026-02-30").with(user("S1001").roles("SUPPORT")))
                .andExpect(status().isBadRequest());
        mvc.perform(get(PATH).param("date", "2026-12-09").with(user("S1001").roles("SUPPORT")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("审计报表暂不可用"));
    }

    private static HttpServer startReporter() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/internal/audit/reports/daily", exchange -> {
                try (exchange) {
                    if (!"date=2026-12-08".equals(exchange.getRequestURI().getRawQuery())) {
                        exchange.sendResponseHeaders(503, -1);
                        return;
                    }
                    byte[] body = "{\"date\":\"2026-12-08\",\"totalReviewed\":2}".getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
            });
            server.start();
            return server;
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
