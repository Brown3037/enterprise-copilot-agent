package com.enterprise.copilot.service;

import com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.copilot.config.MyBatisPlusConfig;
import com.enterprise.copilot.entity.ServiceTicket;
import com.enterprise.copilot.mapper.BizOrderMapper;
import com.enterprise.copilot.mapper.ServiceTicketMapper;
import com.enterprise.copilot.service.AfterSalesTicketService.TicketResult;
import com.enterprise.copilot.service.AfterSalesTicketService.TicketStatus;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@Testcontainers
@SpringJUnitConfig(AfterSalesTicketServiceIT.Config.class)
class AfterSalesTicketServiceIT {

    private static final String USER_ID = "U1001";
    private static final String ORDER_NO = "ORD-2026001";
    private static final String TICKET_TYPE = "REFUND";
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

    @MockitoBean
    private KnowledgeBaseService knowledge;

    @DynamicPropertySource
    static void mysqlProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.datasource.hikari.data-source-properties.socketTimeout", () -> "15000");
    }

    @Test
    void confirmationCannotWriteAnUnownedOrderOrOverridePolicy() {
        String restrictedOrder = "ORD-2026002";
        when(knowledge.ticketRestriction(any(), eq(TICKET_TYPE))).thenReturn(Optional.of("申请条件需人工核验"));

        TicketResult unowned = ticketService.createConfirmedTicket("U1002", restrictedOrder, TICKET_TYPE, "项目取消");
        TicketResult restricted = ticketService.createConfirmedTicket(USER_ID, restrictedOrder, TICKET_TYPE, "项目取消");

        assertThat(unowned.status()).isEqualTo(TicketStatus.REJECTED);
        assertThat(unowned.message()).contains("无权操作");
        assertThat(restricted.status()).isEqualTo(TicketStatus.REJECTED);
        assertThat(restricted.message()).contains("需人工核验");
        assertThat(ticketMapper.selectCount(Wrappers.<ServiceTicket>lambdaQuery()
                .eq(ServiceTicket::getOrderNo, restrictedOrder))).isZero();
    }

    @Test
    void concurrentSubmissionsCreateOneTicketAndReturnItsNumberToAllCallers() throws Exception {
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
        assertThat(ticketsForOrder()).isEmpty();

        List<TicketResult> results = submitConcurrently();

        assertThat(results).filteredOn(result -> result.status() == TicketStatus.CREATED).hasSize(1);
        assertThat(results).filteredOn(result -> result.status() == TicketStatus.EXISTING).hasSize(SUBMISSIONS - 1);
        assertThat(ticketsForOrder()).singleElement().satisfies(ticket -> {
            assertThat(ticket.getTicketNo()).isNotBlank();
            assertThat(ticket.getUserId()).isEqualTo(USER_ID);
            assertThat(ticket.getTicketType()).isEqualTo(TICKET_TYPE);
            assertThat(ticket.getStatus()).isEqualTo("OPEN");
            assertThat(results).extracting(TicketResult::ticketNo).containsOnly(ticket.getTicketNo());
        });
    }

    private List<TicketResult> submitConcurrently() throws Exception {
        var start = new CyclicBarrier(SUBMISSIONS);
        var executor = Executors.newFixedThreadPool(SUBMISSIONS);
        try {
            List<Future<TicketResult>> requests = new ArrayList<>();
            for (int i = 0; i < SUBMISSIONS; i++) {
                boolean confirmed = i % 2 == 0;
                requests.add(executor.submit(() -> {
                    start.await(WAIT_SECONDS, SECONDS);
                    return confirmed
                            ? ticketService.createConfirmedTicket(USER_ID, ORDER_NO, TICKET_TYPE, "项目取消")
                            : ticketService.createWorkflowTicket(USER_ID, ORDER_NO, TICKET_TYPE, "项目取消");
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

    private List<ServiceTicket> ticketsForOrder() {
        return ticketMapper.selectList(Wrappers.<ServiceTicket>lambdaQuery().eq(ServiceTicket::getOrderNo, ORDER_NO));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @MapperScan(basePackageClasses = BizOrderMapper.class)
    @Import({AfterSalesTicketService.class, MyBatisPlusConfig.class})
    @ImportAutoConfiguration({DataSourceAutoConfiguration.class, DataSourceTransactionManagerAutoConfiguration.class,
            MybatisPlusAutoConfiguration.class})
    static class Config {
    }
}
