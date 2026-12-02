package com.enterprise.copilot.service;

import com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration;
import com.enterprise.copilot.common.GlobalExceptionHandler;
import com.enterprise.copilot.config.MyBatisPlusConfig;
import com.enterprise.copilot.controller.InternalBizController;
import com.enterprise.copilot.mapper.BizOrderMapper;
import com.enterprise.copilot.notification.TicketNotificationOutbox;
import com.enterprise.copilot.security.LangGraphInternalAuth;
import com.enterprise.copilot.service.TicketReviewService.Decision;
import com.enterprise.copilot.tools.CustomerServiceTools;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.autoconfigure.sql.init.SqlInitializationAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@EnabledIfSystemProperty(named = "copilot.integration.python", matches = ".+")
@Testcontainers
@SpringBootTest(classes = LangGraphTicketIdempotencyIT.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.address=127.0.0.1", "copilot.langgraph.token=" + LangGraphTicketIdempotencyIT.TOKEN})
@MockitoBean(types = TicketNotificationOutbox.class)
class LangGraphTicketIdempotencyIT {

    static final String TOKEN = "cross-service-idempotency-test";
    private static final String USER_ID = "U1001";
    private static final String ORDER_NO = "ORD-IT-LANGGRAPH-REPLAY";
    private static final String IDEMPOTENCY_HEADER = "Idempotency-Key";
    private static final Pattern UVICORN_PORT = Pattern.compile("Uvicorn running on http://127\\.0\\.0\\.1:(\\d+)");

    @Container
    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0.45")
            .withDatabaseName("enterprise_copilot")
            .withInitScript("db/init.sql");

    @DynamicPropertySource
    static void mysqlProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.sql.init.mode", () -> "always");
        registry.add("spring.sql.init.schema-locations", () -> "classpath:db/ticket-review.sql");
    }

    @LocalServerPort
    private int javaPort;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private TicketReviewService reviews;

    @Autowired
    private ObjectMapper json;

    @MockitoBean
    private KnowledgeBaseService knowledge;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    @Test
    void replaysOriginalReceiptThroughPythonAfterJavaCommittedAndTheCallbackResponseWasLost(@TempDir Path directory)
            throws Exception {
        when(knowledge.workflowManualReview(any())).thenReturn(Optional.empty());
        when(knowledge.ticketRestriction(any(), eq("REFUND"))).thenReturn(Optional.empty());
        jdbc.update("""
                INSERT INTO biz_order (order_no, user_id, product_name, amount, status)
                VALUES (?, ?, '企业级云服务器', 1299.00, 'PENDING_SHIP')
                """, ORDER_NO, USER_ID);

        try (var proxy = new TicketCallbackProxy(javaPort, http)) {
            Path pythonLog = directory.resolve("python.log");
            var python = startPython(proxy.url(), pythonLog);
            try {
                URI workflow = findPythonPort(python, pythonLog).resolve("/workflow/execute");
                String operationKey = "workflow-replay-" + UUID.randomUUID();
                byte[] payload = json.writeValueAsBytes(Map.of(
                        "session_id", "cross-service-replay", "user_id", USER_ID,
                        "message", "请为订单 %s 申请退款，原因是项目取消。".formatted(ORDER_NO),
                        "rag_policy", "未开通的云服务器可登记退款工单。"));

                var failed = execute(workflow, operationKey, payload);
                assertThat(failed.statusCode()).as("first workflow response: %s",
                        new String(failed.body(), StandardCharsets.UTF_8)).isEqualTo(502);
                assertThat(proxy.postResponses).singleElement().satisfies(first -> {
                    assertThat(first.discarded()).isTrue();
                    assertThat(first.key()).isEqualTo(operationKey);
                    assertThat(first.response().statusCode()).isEqualTo(200);
                });
                var first = proxy.postResponses.getFirst();
                var originalReceipt = json.readTree(first.response().body()).path("data");
                assertThat(originalReceipt.path("status").asText()).isEqualTo("CREATED");
                String ticketNo = originalReceipt.path("ticketNo").asText();
                assertThat(ticketNo).startsWith("TKT-");
                assertSingleTicket(ticketNo, "OPEN");

                var review = reviews.review(ticketNo, "S1001", Decision.APPROVED, "审核通过");
                assertThat(review.ticketNo()).isEqualTo(ticketNo);
                assertSingleTicket(ticketNo, "APPROVED");

                var replayed = execute(workflow, operationKey, payload);
                assertThat(replayed.statusCode()).as("replayed workflow response: %s",
                        new String(replayed.body(), StandardCharsets.UTF_8)).isEqualTo(200);
                assertThat(proxy.postResponses).hasSize(2);
                var second = proxy.postResponses.getLast();
                assertThat(second.discarded()).isFalse();
                assertThat(second.key()).isEqualTo(operationKey);
                assertThat(second.response().statusCode()).isEqualTo(200);
                assertThat(json.readTree(second.response().body()).path("data")).isEqualTo(originalReceipt);
                var result = json.readTree(replayed.body());
                assertThat(result.path("route_taken").asText()).isEqualTo("AUTO_TICKET");
                assertThat(result.path("final_reply").asText()).isEqualTo(originalReceipt.path("message").asText());
                assertSingleTicket(ticketNo, "APPROVED");
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM service_ticket_request WHERE ticket_no = ?",
                        Long.class, ticketNo)).isEqualTo(1L);
            } finally {
                stopPython(python);
            }
        }
    }

    private void assertSingleTicket(String ticketNo, String status) {
        assertThat(jdbc.queryForList("""
                SELECT ticket_no, status FROM service_ticket WHERE order_no = ? AND user_id = ?
                """, ORDER_NO, USER_ID)).singleElement().satisfies(row ->
                assertThat(row).containsEntry("ticket_no", ticketNo).containsEntry("status", status));
    }

    private HttpResponse<byte[]> execute(URI workflow, String operationKey, byte[] payload)
            throws IOException, InterruptedException {
        return http.send(HttpRequest.newBuilder(workflow).timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + TOKEN).header(IDEMPOTENCY_HEADER, operationKey)
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(payload)).build(),
                HttpResponse.BodyHandlers.ofByteArray());
    }

    private static Process startPython(URI callbackUrl, Path log) throws IOException {
        var builder = new ProcessBuilder(System.getProperty("copilot.integration.python"), "-m", "uvicorn", "app.main:app",
                "--host", "127.0.0.1", "--port", "0", "--no-access-log")
                .directory(Path.of("python-langgraph-service").toAbsolutePath().toFile())
                .redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().put("JAVA_COPILOT_URL", callbackUrl.toString());
        builder.environment().put("COPILOT_LANGGRAPH_TOKEN", TOKEN);
        builder.environment().put("LANGGRAPH_MODE", "mock");
        builder.environment().put("DEEPSEEK_API_KEY", "");
        return builder.start();
    }

    private URI findPythonPort(Process python, Path log) throws IOException, InterruptedException {
        URI base = await().atMost(Duration.ofSeconds(30)).until(() -> {
            String output = Files.readString(log);
            assertThat(python.isAlive()).as("Python startup output: %s", output).isTrue();
            var bound = UVICORN_PORT.matcher(output);
            return bound.find() ? URI.create("http://127.0.0.1:" + bound.group(1)) : null;
        }, address -> address != null);
        var health = http.send(HttpRequest.newBuilder(base.resolve("/health")).timeout(Duration.ofSeconds(5)).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertThat(health.statusCode()).isEqualTo(200);
        assertThat(json.readTree(health.body()).path("mode").asText()).isEqualTo("mock");
        return base;
    }

    private static void stopPython(Process python) throws InterruptedException {
        python.destroy();
        if (!python.waitFor(5, SECONDS)) {
            python.destroyForcibly();
            assertThat(python.waitFor(5, SECONDS)).as("the Python test process should stop").isTrue();
        }
    }

    private static final class TicketCallbackProxy implements AutoCloseable {

        private final HttpServer server;
        private final URI javaBase;
        private final HttpClient http;
        private final List<Callback> postResponses = new CopyOnWriteArrayList<>();

        private TicketCallbackProxy(int javaPort, HttpClient http) throws IOException {
            this.javaBase = URI.create("http://127.0.0.1:" + javaPort);
            this.http = http;
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/internal/", this::forward);
            server.start();
        }

        private URI url() {
            return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        }

        private void forward(HttpExchange exchange) throws IOException {
            try (exchange) {
                byte[] body = exchange.getRequestBody().readAllBytes();
                var target = URI.create(javaBase + exchange.getRequestURI().toASCIIString());
                var request = HttpRequest.newBuilder(target).timeout(Duration.ofSeconds(4))
                        .method(exchange.getRequestMethod(), body.length == 0
                                ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body));
                for (String name : List.of("Authorization", "Content-Type", IDEMPOTENCY_HEADER)) {
                    Optional.ofNullable(exchange.getRequestHeaders().getFirst(name))
                            .ifPresent(value -> request.header(name, value));
                }

                var response = http.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
                if (exchange.getRequestMethod().equals("POST")
                        && exchange.getRequestURI().getPath().equals("/api/internal/tickets")) {
                    boolean discard = postResponses.isEmpty() && response.statusCode() == 200;
                    postResponses.add(new Callback(exchange.getRequestHeaders().getFirst(IDEMPOTENCY_HEADER),
                            response, discard));
                    if (discard) {
                        // Java already returned a complete response. Close Python's connection before writing any of it.
                        return;
                    }
                }

                response.headers().firstValue("Content-Type")
                        .ifPresent(contentType -> exchange.getResponseHeaders().set("Content-Type", contentType));
                exchange.sendResponseHeaders(response.statusCode(), response.body().length);
                exchange.getResponseBody().write(response.body());
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted forwarding the Java callback", error);
            }
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    private record Callback(String key, HttpResponse<byte[]> response, boolean discarded) {}

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @MapperScan(basePackageClasses = BizOrderMapper.class)
    @Import({GlobalExceptionHandler.class, InternalBizController.class, LangGraphInternalAuth.class,
            AfterSalesTicketService.class, CustomerServiceTools.class, TicketReviewService.class, MyBatisPlusConfig.class})
    @ImportAutoConfiguration({ServletWebServerFactoryAutoConfiguration.class, DispatcherServletAutoConfiguration.class,
            WebMvcAutoConfiguration.class, HttpMessageConvertersAutoConfiguration.class, JacksonAutoConfiguration.class,
            DataSourceAutoConfiguration.class, DataSourceTransactionManagerAutoConfiguration.class,
            JdbcTemplateAutoConfiguration.class, SqlInitializationAutoConfiguration.class, MybatisPlusAutoConfiguration.class})
    static class Config {

        @Bean
        SimpleMeterRegistry meters() {
            return new SimpleMeterRegistry();
        }
    }
}
