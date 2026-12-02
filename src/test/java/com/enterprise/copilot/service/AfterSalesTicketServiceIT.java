package com.enterprise.copilot.service;

import com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.copilot.common.GlobalExceptionHandler;
import com.enterprise.copilot.config.MyBatisPlusConfig;
import com.enterprise.copilot.controller.InternalBizController;
import com.enterprise.copilot.entity.ServiceTicket;
import com.enterprise.copilot.mapper.BizOrderMapper;
import com.enterprise.copilot.mapper.ServiceTicketMapper;
import com.enterprise.copilot.notification.TicketNotificationOutbox;
import com.enterprise.copilot.security.LangGraphInternalAuth;
import com.enterprise.copilot.service.AfterSalesTicketService.TicketResult;
import com.enterprise.copilot.service.AfterSalesTicketService.TicketStatus;
import com.enterprise.copilot.service.TicketReviewService.Decision;
import com.enterprise.copilot.tools.CustomerServiceTools;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.autoconfigure.sql.init.SqlInitializationAutoConfiguration;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers
@SpringJUnitConfig(AfterSalesTicketServiceIT.Config.class)
@MockitoBean(types = TicketNotificationOutbox.class)
class AfterSalesTicketServiceIT {

    private static final String USER_ID = "U1001";
    private static final String ORDER_NO = "ORD-2026001";
    private static final String TICKET_TYPE = "REFUND";
    private static final String REASON = "项目取消";
    private static final String WORKFLOW_TOKEN = "workflow-idempotency-test-token";
    private static final int SUBMISSIONS = 8;
    private static final long WAIT_SECONDS = 15;

    @Container
    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0.45")
            .withDatabaseName("enterprise_copilot")
            .withInitScript("db/init.sql");

    @Autowired
    private AfterSalesTicketService ticketService;

    @Autowired
    private ServiceTicketMapper ticketMapper;

    @Autowired
    private TicketReviewService reviews;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private KnowledgeBaseService knowledge;

    private final ObjectMapper json = new ObjectMapper();

    @DynamicPropertySource
    static void mysqlProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.datasource.hikari.data-source-properties.socketTimeout", () -> "15000");
        registry.add("spring.sql.init.mode", () -> "always");
        registry.add("spring.sql.init.schema-locations", () -> "classpath:db/ticket-review.sql");
    }

    @Test
    void concurrentSubmissionsCreateOneTicketAndReturnItsNumberToAllCallers() throws Exception {
        allowRefundWhileRequestsContend();
        assertThat(ticketsForOrder(ORDER_NO)).isEmpty();

        List<TicketResult> results = submitConcurrently(() ->
                ticketService.createWorkflowTicket(USER_ID, ORDER_NO, TICKET_TYPE, REASON));

        assertThat(results).filteredOn(result -> result.status() == TicketStatus.CREATED).hasSize(1);
        assertThat(results).filteredOn(result -> result.status() == TicketStatus.EXISTING).hasSize(SUBMISSIONS - 1);
        assertThat(ticketsForOrder(ORDER_NO)).singleElement().satisfies(ticket -> {
            assertThat(ticket.getTicketNo()).isNotBlank();
            assertThat(ticket.getUserId()).isEqualTo(USER_ID);
            assertThat(ticket.getTicketType()).isEqualTo(TICKET_TYPE);
            assertThat(ticket.getStatus()).isEqualTo("OPEN");
            assertThat(results).extracting(TicketResult::ticketNo).containsOnly(ticket.getTicketNo());
        });
    }

    @Test
    void retryAfterReviewReplaysTheLostReceiptAndRejectsChangesToTheRequest() throws Exception {
        when(knowledge.workflowManualReview(any())).thenReturn(Optional.empty());
        when(knowledge.ticketRestriction(any(), eq(TICKET_TYPE))).thenReturn(Optional.empty());
        String orderNo = createOrder("ORD-IT-RETRY-AFTER-REVIEW");
        String key = UUID.randomUUID().toString();
        var mvc = MockMvcBuilders.standaloneSetup(new InternalBizController(new LangGraphInternalAuth(WORKFLOW_TOKEN),
                        mock(CustomerServiceTools.class), knowledge, ticketService, new SimpleMeterRegistry()))
                .setControllerAdvice(new GlobalExceptionHandler()).build();

        // The test observes the response before discarding it. The retry uses only the original request and key.
        var lostResponse = postTicket(mvc, orderNo, REASON, key).andExpect(status().isOk()).andReturn().getResponse();
        var originalReceipt = json.readTree(lostResponse.getContentAsByteArray()).path("data");
        assertThat(originalReceipt.path("status").asText()).isEqualTo("CREATED");
        var tickets = ticketsForOrder(orderNo);
        assertThat(tickets).singleElement().satisfies(ticket ->
                assertThat(ticket.getStatus()).isEqualTo("OPEN"));
        String ticketNo = tickets.getFirst().getTicketNo();
        assertThat(originalReceipt.path("ticketNo").asText()).isEqualTo(ticketNo);
        reviews.review(ticketNo, "S1001", Decision.APPROVED, "审核通过");

        var retryResponse = postTicket(mvc, orderNo, REASON, key).andExpect(status().isOk()).andReturn().getResponse();
        assertThat(json.readTree(retryResponse.getContentAsByteArray()).path("data")).isEqualTo(originalReceipt);
        postTicket(mvc, orderNo, "其他原因", key).andExpect(status().isConflict());
        assertThat(ticketsForOrder(orderNo)).singleElement().satisfies(ticket -> {
            assertThat(ticket.getTicketNo()).isEqualTo(ticketNo);
            assertThat(ticket.getStatus()).isEqualTo("APPROVED");
            assertThat(ticket.getReason()).isEqualTo(REASON);
        });
    }

    @Test
    void sameKeyConcurrentSubmissionsReplayTheSameCreationReceipt() throws Exception {
        allowRefundWhileRequestsContend();
        String orderNo = createOrder("ORD-IT-RETRY-CONCURRENT");
        String key = UUID.randomUUID().toString();
        List<TicketResult> results = submitConcurrently(() ->
                ticketService.createWorkflowTicket(USER_ID, orderNo, TICKET_TYPE, REASON, key));

        var originalReceipt = results.getFirst();
        assertThat(originalReceipt.status()).isEqualTo(TicketStatus.CREATED);
        assertThat(results).containsOnly(originalReceipt);
        assertThat(ticketsForOrder(orderNo)).singleElement().satisfies(ticket -> {
            assertThat(ticket.getTicketNo()).isEqualTo(originalReceipt.ticketNo());
            assertThat(ticket.getStatus()).isEqualTo("OPEN");
        });
    }

    private ResultActions postTicket(MockMvc mvc, String orderNo, String reason, String key) throws Exception {
        return mvc.perform(post("/api/internal/tickets").header(HttpHeaders.AUTHORIZATION, "Bearer " + WORKFLOW_TOKEN)
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("userId", USER_ID, "orderNo", orderNo,
                        "ticketType", TICKET_TYPE, "reason", reason))));
    }

    private String createOrder(String orderNo) {
        jdbc.update("""
                INSERT INTO biz_order (order_no, user_id, product_name, amount, status)
                VALUES (?, ?, '企业级云服务器', 1299.00, 'PENDING_SHIP')
                """, orderNo, USER_ID);
        return orderNo;
    }

    private void allowRefundWhileRequestsContend() {
        when(knowledge.workflowManualReview(any())).thenReturn(Optional.empty());
        var firstPolicyCheck = new AtomicBoolean(true);
        var competingPolicyCheck = new CountDownLatch(1);
        when(knowledge.ticketRestriction(any(), eq(TICKET_TYPE))).thenAnswer(invocation -> {
            // Hold the first transaction after its duplicate lookup so another submission can contend with it.
            if (firstPolicyCheck.getAndSet(false)) {
                competingPolicyCheck.await(1, SECONDS);
            } else {
                competingPolicyCheck.countDown();
            }
            return Optional.empty();
        });
    }

    private List<TicketResult> submitConcurrently(Callable<TicketResult> submit) throws Exception {
        var start = new CyclicBarrier(SUBMISSIONS);
        var executor = Executors.newFixedThreadPool(SUBMISSIONS);
        try {
            List<Future<TicketResult>> requests = new ArrayList<>();
            for (int i = 0; i < SUBMISSIONS; i++) {
                requests.add(executor.submit(() -> {
                    start.await(WAIT_SECONDS, SECONDS);
                    return submit.call();
                }));
            }
            List<TicketResult> results = new ArrayList<>();
            for (Future<TicketResult> request : requests) {
                results.add(request.get(WAIT_SECONDS, SECONDS));
            }
            return results;
        } finally {
            executor.shutdownNow();
        }
    }

    private List<ServiceTicket> ticketsForOrder(String orderNo) {
        return ticketMapper.selectList(Wrappers.<ServiceTicket>lambdaQuery().eq(ServiceTicket::getOrderNo, orderNo));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @MapperScan(basePackageClasses = BizOrderMapper.class)
    @Import({AfterSalesTicketService.class, TicketReviewService.class, MyBatisPlusConfig.class})
    @ImportAutoConfiguration({DataSourceAutoConfiguration.class, DataSourceTransactionManagerAutoConfiguration.class,
            JdbcTemplateAutoConfiguration.class, SqlInitializationAutoConfiguration.class, MybatisPlusAutoConfiguration.class})
    static class Config {
    }
}
