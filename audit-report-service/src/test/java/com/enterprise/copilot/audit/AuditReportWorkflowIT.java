package com.enterprise.copilot.audit;

import com.enterprise.copilot.audit.event.TicketReviewedAuditEvent;
import com.enterprise.copilot.audit.report.DailyReportWriter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.oracle.OracleContainer;

import java.sql.Date;
import java.time.Duration;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AuditReportWorkflowIT {

    private static final String TOPIC = "copilot.ticket.reviewed.v1";
    private static final String GROUP = "audit-report-workflow-test";
    private static final Duration WAIT = Duration.ofSeconds(45);

    @Container
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.3.2");

    @Container
    static final OracleContainer ORACLE = new OracleContainer("gvenzl/oracle-free:23.26.4-slim-faststart")
            .withStartupTimeout(Duration.ofMinutes(4));

    @DynamicPropertySource
    static void services(DynamicPropertyRegistry properties) {
        properties.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        properties.add("spring.kafka.consumer.group-id", () -> GROUP);
        properties.add("spring.kafka.listener.auto-startup", () -> false);
        properties.add("spring.datasource.url", ORACLE::getJdbcUrl);
        properties.add("spring.datasource.username", ORACLE::getUsername);
        properties.add("spring.datasource.password", ORACLE::getPassword);
    }

    @Autowired
    KafkaListenerEndpointRegistry listeners;

    @Autowired
    KafkaTemplate<String, String> kafka;

    @Autowired
    ObjectMapper json;

    @Autowired
    TestRestTemplate http;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    DailyReportWriter writer;

    @Test
    void drainsBacklogAndRebuildsTheReportFromKafkaWithoutDuplicateRows() throws Exception {
        LocalDate day = LocalDate.of(2026, 12, 8);
        MessageListenerContainer listener = listeners.getListenerContainer("ticket-review-audit");
        assertThat(listener).isNotNull();
        assertThat(listener.isRunning()).isFalse();
        assertThat(report(day).path("totalReviewed").asLong()).isZero();

        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG,
                KAFKA.getBootstrapServers()))) {
            Map<TopicPartition, Long> sentOffsets = new HashMap<>();
            var approved = audit("TKT-AUDIT-1", "APPROVED", day, 30);
            var rejected = audit("TKT-AUDIT-2", "REJECTED", day, 90);
            send(approved.ticketNo(), json.writeValueAsString(approved), sentOffsets);
            send(approved.ticketNo(), json.writeValueAsString(approved), sentOffsets);
            send(rejected.ticketNo(), json.writeValueAsString(rejected), sentOffsets);
            var tomorrow = audit("TKT-AUDIT-3", "APPROVED", day.plusDays(1), 12);
            send(tomorrow.ticketNo(), json.writeValueAsString(tomorrow), sentOffsets);
            var conflicting = new TicketReviewedAuditEvent(1, approved.eventId(), approved.ticketNo(),
                    approved.ticketType(), approved.decision(), approved.reviewedAt(), 31);
            send(conflicting.ticketNo(), json.writeValueAsString(conflicting), sentOffsets);

            listener.start();
            waitForCommit(admin, sentOffsets);
            assertThat(latestDeadLetterOffset(admin, sentOffsets)).isPositive();
            assertReport(day);
            assertThat(report(day.plusDays(1)).path("totalReviewed").asLong()).isEqualTo(1);
            refreshFromTwoWriters(day);
            assertThat(report(day).path("snapshotRefreshedAt").isTextual()).isTrue();

            var stopped = new CountDownLatch(1);
            listener.stop(stopped::countDown);
            assertThat(stopped.await(30, TimeUnit.SECONDS)).isTrue();
            jdbc.update("DELETE FROM ticket_review_audit");
            jdbc.update("DELETE FROM audit_daily_report");
            assertThat(report(day).path("totalReviewed").asLong()).isZero();
            rewind(admin, sentOffsets);

            listener.start();
            waitForCommit(admin, sentOffsets);
            assertReport(day);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM ticket_review_audit", Long.class)).isEqualTo(3L);
        }
    }

    private void refreshFromTwoWriters(LocalDate day) throws Exception {
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> writer.refresh(day));
            var second = workers.submit(() -> writer.refresh(day));
            first.get(15, TimeUnit.SECONDS);
            second.get(15, TimeUnit.SECONDS);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_daily_report WHERE report_date = ?",
                Long.class, Date.valueOf(day))).isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT reviewed_count FROM audit_daily_report WHERE report_date = ?",
                Long.class, Date.valueOf(day))).isEqualTo(2L);
    }

    private void rewind(Admin admin, Map<TopicPartition, Long> sentOffsets) throws Exception {
        Map<TopicPartition, OffsetAndMetadata> beginning = new HashMap<>();
        sentOffsets.keySet().forEach(partition -> beginning.put(partition, new OffsetAndMetadata(0)));
        admin.alterConsumerGroupOffsets(GROUP, beginning).all().get(10, TimeUnit.SECONDS);
    }

    private void waitForCommit(Admin admin, Map<TopicPartition, Long> expected) {
        await().atMost(WAIT).untilAsserted(() -> {
            var committed = admin.listConsumerGroupOffsets(GROUP).partitionsToOffsetAndMetadata()
                    .get(5, TimeUnit.SECONDS);
            assertThat(committed).containsKeys(expected.keySet().toArray(TopicPartition[]::new));
            expected.forEach((partition, offset) -> assertThat(committed.get(partition).offset()).isEqualTo(offset));
        });
    }

    private long latestDeadLetterOffset(Admin admin, Map<TopicPartition, Long> sentOffsets) throws Exception {
        var partitions = new HashMap<TopicPartition, OffsetSpec>();
        sentOffsets.keySet().forEach(partition ->
                partitions.put(new TopicPartition(TOPIC + ".DLT", partition.partition()), OffsetSpec.latest()));
        return admin.listOffsets(partitions).all().get(5, TimeUnit.SECONDS).values().stream()
                .mapToLong(info -> info.offset()).sum();
    }

    private void send(String key, String value, Map<TopicPartition, Long> sentOffsets) throws Exception {
        var published = kafka.send(TOPIC, key, value).get(15, TimeUnit.SECONDS).getRecordMetadata();
        sentOffsets.put(new TopicPartition(published.topic(), published.partition()), published.offset() + 1);
    }

    private void assertReport(LocalDate day) {
        var current = report(day);
        assertThat(current.path("date").asText()).isEqualTo(day.toString());
        assertThat(current.path("totalReviewed").asLong()).isEqualTo(2);
        assertThat(current.path("totalReviewDurationSeconds").asLong()).isEqualTo(120);
        assertThat(current.path("averageReviewDurationSeconds").decimalValue()).isEqualByComparingTo("60");
        var groups = current.path("groups");
        assertThat(groups.size()).isEqualTo(2);
        assertThat(groups.get(0).path("decision").asText()).isEqualTo("APPROVED");
        assertThat(groups.get(1).path("decision").asText()).isEqualTo("REJECTED");
    }

    private JsonNode report(LocalDate date) {
        var response = http.getForEntity("/internal/audit/reports/daily?date={date}", JsonNode.class, date);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        return response.getBody();
    }

    private static TicketReviewedAuditEvent audit(String ticketNo, String decision, LocalDate day, long seconds) {
        return new TicketReviewedAuditEvent(1, UUID.randomUUID().toString(), ticketNo, "REFUND", decision,
                day.atStartOfDay().plusNanos(123_456_000), seconds);
    }
}
