package com.enterprise.copilot.audit;

import com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration;
import com.enterprise.copilot.mapper.ServiceTicketMapper;
import com.enterprise.copilot.notification.TicketNotificationOutbox;
import com.enterprise.copilot.service.TicketReviewService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.autoconfigure.sql.init.SqlInitializationAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;

@Testcontainers
@SpringBootTest(classes = TicketAuditPublishingIT.Config.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "copilot.audit.kafka.enabled=true")
class TicketAuditPublishingIT {
    private static final String TOPIC = "copilot.ticket.reviewed.v1";

    @Container
    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0.45")
            .withDatabaseName("enterprise_copilot")
            .withInitScript("db/init.sql");

    @Container
    private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.3.2");

    @DynamicPropertySource
    static void configureEndpoints(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private TicketReviewService reviews;

    @Autowired
    private TicketAuditOutbox auditOutbox;

    @Autowired
    private PlatformTransactionManager transactions;

    @Autowired
    private ObjectMapper json;

    @MockitoSpyBean
    private KafkaTemplate<?, ?> kafka;

    @Test
    void auditAndNotificationShareTheReviewTransactionAndRollback() {
        String ticket = createOpenTicket();

        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            reviews.review(ticket, "S1001", TicketReviewService.Decision.APPROVED, "Rollback audit test");
            assertThat(auditEventId(ticket)).isEqualTo(notificationEventId(ticket));
            status.setRollbackOnly();
        });

        assertThat(jdbc.queryForObject("SELECT status FROM service_ticket WHERE ticket_no = ?", String.class, ticket))
                .isEqualTo("OPEN");
        assertThat(jdbc.queryForList("SELECT ticket_no FROM ticket_review WHERE ticket_no = ?", String.class, ticket))
                .isEmpty();
        assertThat(jdbc.queryForList("SELECT event_id FROM ticket_audit_outbox WHERE ticket_no = ?", String.class, ticket))
                .isEmpty();
        assertThat(jdbc.queryForList("SELECT event_id FROM ticket_notification_outbox WHERE ticket_no = ?", String.class,
                ticket)).isEmpty();
    }

    @Test
    void failedPublishKeepsTheEventPendingUntilKafkaAcknowledgesTheRetry() throws Exception {
        String ticket = createOpenTicket();
        var review = reviews.review(ticket, "S1001", TicketReviewService.Decision.REJECTED, "Private audit test reason");
        String eventId = auditEventId(ticket);
        assertThat(eventId).isEqualTo(notificationEventId(ticket));

        doReturn(CompletableFuture.failedFuture(new IllegalStateException("simulated failed acknowledgment")))
                .doCallRealMethod().when(kafka).send(eq(TOPIC), argThat(ticket::equals), any());
        assertThat(auditOutbox.publishNext()).isTrue();
        assertThat(jdbc.queryForMap("""
                SELECT published_at, publish_attempts FROM ticket_audit_outbox WHERE event_id = ?
                """, eventId)).containsEntry("published_at", null).containsEntry("publish_attempts", 1);
        jdbc.update("UPDATE ticket_audit_outbox SET next_attempt_at = CURRENT_TIMESTAMP(6) WHERE event_id = ?", eventId);

        assertThat(auditOutbox.publishNext()).isTrue();
        assertThat(auditOutbox.publishNext()).isFalse();
        assertThat(jdbc.queryForMap("""
                SELECT published_at, publish_attempts FROM ticket_audit_outbox WHERE event_id = ?
                """, eventId)).containsEntry("publish_attempts", 2).doesNotContainEntry("published_at", null);

        var records = new ArrayList<ConsumerRecord<String, String>>();
        try (var consumer = new KafkaConsumer<String, String>(Map.of(
                "bootstrap.servers", KAFKA.getBootstrapServers(),
                "group.id", "audit-publish-test-" + UUID.randomUUID(),
                "auto.offset.reset", "earliest",
                "key.deserializer", StringDeserializer.class.getName(),
                "value.deserializer", StringDeserializer.class.getName()))) {
            consumer.subscribe(List.of(TOPIC));
            await().atMost(Duration.ofSeconds(20)).until(() -> {
                consumer.poll(Duration.ofMillis(250)).records(TOPIC).forEach(records::add);
                return !records.isEmpty();
            });
        }
        assertThat(records).singleElement().satisfies(record -> {
            assertThat(record.key()).isEqualTo(ticket);
            var payload = json.readTree(record.value());
            assertThat(payload.properties().stream().map(Map.Entry::getKey).toList()).containsExactlyInAnyOrder(
                    "schemaVersion", "eventId", "ticketNo", "ticketType", "decision", "reviewedAt", "reviewDurationSeconds");
            assertThat(payload.get("schemaVersion").asInt()).isEqualTo(1);
            assertThat(payload.get("eventId").asText()).isEqualTo(eventId);
            assertThat(payload.get("ticketNo").asText()).isEqualTo(ticket);
            assertThat(payload.get("ticketType").asText()).isEqualTo("REFUND");
            assertThat(payload.get("decision").asText()).isEqualTo("REJECTED");
            assertThat(LocalDateTime.parse(payload.get("reviewedAt").asText())).isEqualTo(review.reviewedAt());
            assertThat(payload.get("reviewDurationSeconds").asLong()).isGreaterThanOrEqualTo(20);
        });
        assertThat(jdbc.queryForObject("SELECT published_at FROM ticket_notification_outbox WHERE event_id = ?",
                LocalDateTime.class, eventId)).isNull();
    }

    private String createOpenTicket() {
        String ticket = "TKT-AUDIT-" + UUID.randomUUID().toString().substring(0, 18);
        jdbc.update("""
                INSERT INTO service_ticket (ticket_no, order_no, user_id, ticket_type, reason, create_time)
                VALUES (?, 'ORD-2026001', 'U1001', 'REFUND', 'Original request', CURRENT_TIMESTAMP - INTERVAL 20 SECOND)
                """, ticket);
        return ticket;
    }

    private String auditEventId(String ticket) {
        return jdbc.queryForObject("SELECT event_id FROM ticket_audit_outbox WHERE ticket_no = ?", String.class, ticket);
    }

    private String notificationEventId(String ticket) {
        return jdbc.queryForObject("SELECT event_id FROM ticket_notification_outbox WHERE ticket_no = ?", String.class,
                ticket);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @MapperScan(basePackageClasses = ServiceTicketMapper.class)
    @Import({TicketReviewService.class, TicketNotificationOutbox.class, TicketAuditOutbox.class,
            TicketAuditKafkaConfig.class})
    @ImportAutoConfiguration({DataSourceAutoConfiguration.class, DataSourceTransactionManagerAutoConfiguration.class,
            JdbcTemplateAutoConfiguration.class, SqlInitializationAutoConfiguration.class, MybatisPlusAutoConfiguration.class,
            JacksonAutoConfiguration.class, RabbitAutoConfiguration.class, KafkaAutoConfiguration.class})
    static class Config {
    }
}
