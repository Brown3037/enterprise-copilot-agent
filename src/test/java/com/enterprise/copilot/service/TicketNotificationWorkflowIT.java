package com.enterprise.copilot.service;

import com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration;
import com.enterprise.copilot.config.MyBatisPlusConfig;
import com.enterprise.copilot.mapper.ServiceTicketMapper;
import com.enterprise.copilot.notification.TicketNotificationOutbox;
import com.enterprise.copilot.notification.TicketNotificationRabbitConfig;
import com.enterprise.copilot.notification.TicketNotificationService;
import com.enterprise.copilot.notification.TicketReviewedEvent;
import com.enterprise.copilot.service.TicketReviewService.Decision;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.actuate.autoconfigure.metrics.MetricsAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.metrics.export.simple.SimpleMetricsExportAutoConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.autoconfigure.sql.init.SqlInitializationAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@Testcontainers
@SpringBootTest(classes = TicketNotificationWorkflowIT.Config.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "copilot.notifications.poll-interval-ms=3600000")
class TicketNotificationWorkflowIT {

    private static final String USER = "U1001";
    private static final String REVIEWER = "S1001";
    private static final String REASON = "Policy review completed";
    private static final Duration AWAIT_TIMEOUT = Duration.ofSeconds(15);

    @Container
    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0.45")
            .withDatabaseName("enterprise_copilot")
            .withInitScript("db/init.sql");

    @Container
    private static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.3.8-alpine")
            .withAdminUser("copilot-test")
            .withAdminPassword("copilot-test-password");

    @DynamicPropertySource
    static void configureEndpoints(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.rabbitmq.host", RABBIT::getHost);
        registry.add("spring.rabbitmq.port", RABBIT::getAmqpPort);
        registry.add("spring.rabbitmq.username", RABBIT::getAdminUsername);
        registry.add("spring.rabbitmq.password", RABBIT::getAdminPassword);
    }

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private TicketReviewService reviews;

    @Autowired
    private TicketNotificationOutbox outbox;

    @Autowired
    private RabbitTemplate rabbit;

    @Autowired
    private AmqpAdmin rabbitAdmin;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private MeterRegistry meters;

    @MockitoSpyBean
    private TicketNotificationService notifications;

    @ParameterizedTest
    @EnumSource(Decision.class)
    void commitsTheReviewAndOutboxAndDeliversTheFinalStatus(Decision decision) throws Exception {
        String ticketNo = createOpenTicket();

        var result = reviews.review(ticketNo, REVIEWER, decision, REASON);

        assertThat(result.ticketNo()).isEqualTo(ticketNo);
        assertThat(result.status()).isEqualTo(decision.name());
        assertThat(result.reviewerId()).isEqualTo(REVIEWER);
        assertThat(result.reviewedAt()).isNotNull();
        assertThat(ticketStatus(ticketNo)).isEqualTo(decision.name());
        assertThat(jdbc.queryForObject("SELECT reason FROM ticket_review WHERE ticket_no = ?", String.class, ticketNo))
                .isEqualTo(REASON);
        String payload = jdbc.queryForObject(
                "SELECT payload FROM ticket_notification_outbox WHERE ticket_no = ? AND published_at IS NULL",
                String.class, ticketNo);
        var event = json.readValue(payload, TicketReviewedEvent.class);
        assertThat(event).isEqualTo(new TicketReviewedEvent(event.eventId(), ticketNo, USER, decision.name(), REASON));
        assertThat(inboxCount(event.eventId())).isZero();

        Decision competingDecision = decision == Decision.APPROVED ? Decision.REJECTED : Decision.APPROVED;
        assertThatThrownBy(() -> reviews.review(ticketNo, "S1002", competingDecision, "Another decision"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(outboxCount(ticketNo)).isEqualTo(1L);

        assertThat(outbox.publishNext()).isTrue();
        await().atMost(AWAIT_TIMEOUT).untilAsserted(() ->
                assertThat(inboxCount(event.eventId())).isEqualTo(1L));

        assertThat(jdbc.queryForObject("SELECT published_at FROM ticket_notification_outbox WHERE event_id = ?",
                java.sql.Timestamp.class, event.eventId())).isNotNull();
        assertThat(jdbc.queryForMap("""
                SELECT recipient_user_id, ticket_no, status, reason FROM service_notification WHERE event_id = ?
                """, event.eventId())).containsEntry("recipient_user_id", USER).containsEntry("ticket_no", ticketNo)
                .containsEntry("status", decision.name()).containsEntry("reason", REASON);
        assertThat(notifications.listForUser("U1002", 20)).isEmpty();
    }

    @Test
    void rollbackLeavesTheTicketOpenAndRemovesBothReviewAndOutbox() {
        String ticketNo = createOpenTicket();
        var transaction = new TransactionTemplate(transactionManager);

        transaction.executeWithoutResult(status -> {
            reviews.review(ticketNo, REVIEWER, Decision.APPROVED, REASON);
            assertThat(ticketStatus(ticketNo)).isEqualTo("APPROVED");
            assertThat(outboxCount(ticketNo)).isEqualTo(1L);
            status.setRollbackOnly();
        });

        assertThat(ticketStatus(ticketNo)).isEqualTo("OPEN");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ticket_review WHERE ticket_no = ?", Long.class, ticketNo))
                .isZero();
        assertThat(outboxCount(ticketNo)).isZero();
    }

    @Test
    void unroutablePublicationStaysInTheOutboxAndIsRetriedWhenRoutingReturns() {
        String ticketNo = createOpenTicket();
        reviews.review(ticketNo, REVIEWER, Decision.APPROVED, REASON);
        String eventId = jdbc.queryForObject("SELECT event_id FROM ticket_notification_outbox WHERE ticket_no = ?",
                String.class, ticketNo);
        var binding = BindingBuilder.bind(new Queue(TicketNotificationRabbitConfig.QUEUE))
                .to(new DirectExchange(TicketNotificationRabbitConfig.EXCHANGE))
                .with(TicketNotificationRabbitConfig.ROUTING_KEY);
        rabbitAdmin.removeBinding(binding);
        try {
            assertThat(outbox.publishNext()).isTrue();
            assertThat(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM ticket_notification_outbox
                    WHERE event_id = ? AND published_at IS NULL AND publish_attempts = 1
                      AND next_attempt_at > created_at
                    """, Long.class, eventId)).isEqualTo(1L);
            assertThat(inboxCount(eventId)).isZero();
        } finally {
            rabbitAdmin.declareBinding(binding);
        }

        jdbc.update("UPDATE ticket_notification_outbox SET next_attempt_at = CURRENT_TIMESTAMP(6) WHERE event_id = ?",
                eventId);
        assertThat(outbox.publishNext()).isTrue();
        await().atMost(AWAIT_TIMEOUT).untilAsserted(() -> assertThat(inboxCount(eventId)).isEqualTo(1L));
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM ticket_notification_outbox
                WHERE event_id = ? AND published_at IS NOT NULL AND publish_attempts = 2
                """, Long.class, eventId)).isEqualTo(1L);
    }

    @Test
    void outboxBacklogIsVisibleWhileRabbitIsDownAndDrainsAfterRecovery() throws Exception {
        var pending = meters.get("copilot.ticket.outbox.pending").gauge();
        var oldest = meters.get("copilot.ticket.outbox.oldest.pending.age").timeGauge();
        assertThat(pending.value()).isZero();
        assertThat(oldest.value(SECONDS)).isZero();

        List<String> eventIds;
        double oldestObservedDuringOutage;
        long brokerRecoveredAt;
        try {
            controlRabbit("stop_app");
            String oldestEventId = approveNewTicketAndReadEventId();
            // Separate the oldest event from the two newer ones enough to check which timestamp the meter uses.
            await().atMost(AWAIT_TIMEOUT).until(() -> pendingAgeSeconds(oldestEventId) >= 0.1);
            eventIds = List.of(oldestEventId, approveNewTicketAndReadEventId(), approveNewTicketAndReadEventId());

            assertThat(outbox.publishNext()).isTrue();
            assertThat(pending.value()).isEqualTo(3.0);
            double oldestAgeBeforeSample = pendingAgeSeconds(oldestEventId);
            oldestObservedDuringOutage = oldest.value(SECONDS);
            assertThat(oldestObservedDuringOutage).isPositive()
                    .isBetween(oldestAgeBeforeSample, pendingAgeSeconds(oldestEventId));
            assertThat(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM ticket_notification_outbox
                    WHERE event_id = ? AND published_at IS NULL AND publish_attempts = 1
                      AND next_attempt_at > CURRENT_TIMESTAMP(6)
                    """, Long.class, oldestEventId)).isEqualTo(1L);
            assertThat(eventIds).allSatisfy(eventId -> assertThat(inboxCount(eventId)).isZero());
        } finally {
            controlRabbit("start_app");
            brokerRecoveredAt = System.nanoTime();
        }

        long drainObservedAt = await().pollDelay(Duration.ZERO).atMost(AWAIT_TIMEOUT).until(() -> {
            outbox.publishPending();
            return pending.value() == 0.0 && oldest.value(SECONDS) == 0.0 ? System.nanoTime() : null;
        }, Objects::nonNull);
        long drainMs = Duration.ofNanos(drainObservedAt - brokerRecoveredAt).toMillis();

        await().atMost(AWAIT_TIMEOUT).untilAsserted(() ->
                assertThat(eventIds).allSatisfy(eventId -> assertThat(inboxCount(eventId)).isEqualTo(1L)));
        assertThat(eventIds).allSatisfy(eventId -> assertThat(jdbc.queryForObject(
                "SELECT published_at FROM ticket_notification_outbox WHERE event_id = ?",
                java.sql.Timestamp.class, eventId)).isNotNull());
        System.out.printf(Locale.ROOT, "outboxDrainMs=%d backlogEvents=%d oldestPendingAgeSeconds=%.6f%n",
                drainMs, eventIds.size(), oldestObservedDuringOutage);
    }

    @Test
    void republishesAfterConfirmedRelayExitsBeforeCommit(@TempDir Path processDirectory) throws Exception {
        String ticketNo = createOpenTicket();
        reviews.review(ticketNo, REVIEWER, Decision.APPROVED, REASON);
        String payload = jdbc.queryForObject("SELECT payload FROM ticket_notification_outbox WHERE ticket_no = ?",
                String.class, ticketNo);
        var event = json.readValue(payload, TicketReviewedEvent.class);
        var deliveriesCompleted = new CountDownLatch(2);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            deliveriesCompleted.countDown();
            return null;
        }).when(notifications).store(event);

        haltRelayBeforeCommit(processDirectory, event.eventId());

        assertThat(jdbc.queryForMap("""
                SELECT published_at, publish_attempts FROM ticket_notification_outbox WHERE event_id = ?
                """, event.eventId())).containsEntry("published_at", null).containsEntry("publish_attempts", 0);
        await().atMost(AWAIT_TIMEOUT).untilAsserted(() -> {
            assertThat(deliveriesCompleted.getCount()).isEqualTo(1L);
            assertThat(inboxCount(event.eventId())).isEqualTo(1L);
        });

        long recoveryStarted = System.nanoTime();
        // MySQL may still be releasing the crashed process's row lock when the replacement first polls.
        await().pollDelay(Duration.ZERO).atMost(AWAIT_TIMEOUT).until(outbox::publishNext);
        assertThat(deliveriesCompleted.await(AWAIT_TIMEOUT.toSeconds(), SECONDS)).isTrue();
        long recoveryMs = Duration.ofNanos(System.nanoTime() - recoveryStarted).toMillis();

        verify(notifications, times(2)).store(event);
        assertThat(inboxCount(event.eventId())).isEqualTo(1L);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM ticket_notification_outbox
                WHERE event_id = ? AND published_at IS NOT NULL AND publish_attempts = 1
                """, Long.class, event.eventId())).isEqualTo(1L);
        System.out.println("relayRecoveryMs=" + recoveryMs);
    }

    @Test
    void twoBrokerDeliveriesOfTheSameEventCreateExactlyOneNotification() throws Exception {
        var event = newEvent();
        var deliveriesCompleted = new CountDownLatch(2);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            deliveriesCompleted.countDown();
            return null;
        }).when(notifications).store(event);

        send(event);
        send(event);

        assertThat(deliveriesCompleted.await(AWAIT_TIMEOUT.toSeconds(), SECONDS)).isTrue();
        verify(notifications, times(2)).store(event);
        assertThat(inboxCount(event.eventId())).isEqualTo(1L);
    }

    @Test
    void aTransientConsumerFailureIsRetriedAndCanCreateTheNotification() throws Exception {
        var event = newEvent();
        var attempts = new AtomicInteger();
        doAnswer(invocation -> {
            if (attempts.incrementAndGet() == 1) {
                throw new IllegalStateException("Temporary inbox write failure");
            }
            return invocation.callRealMethod();
        }).when(notifications).store(event);

        send(event);

        await().atMost(AWAIT_TIMEOUT).untilAsserted(() ->
                assertThat(inboxCount(event.eventId())).isEqualTo(1L));
        assertThat(attempts.get()).isEqualTo(2);
        verify(notifications, times(2)).store(event);
    }

    @Test
    void permanentConsumerFailureReachesTheBrokerDeadLetterQueueAfterThreeAttempts() throws Exception {
        var event = newEvent();
        doThrow(new IllegalStateException("Inbox write permanently failed")).when(notifications).store(event);

        send(event);

        var deadLetter = rabbit.receive(TicketNotificationRabbitConfig.DEAD_LETTER_QUEUE, AWAIT_TIMEOUT.toMillis());
        assertThat(deadLetter).isNotNull();
        assertThat(json.readValue(deadLetter.getBody(), TicketReviewedEvent.class)).isEqualTo(event);
        assertThat(deadLetter.getMessageProperties().getXDeathHeader()).singleElement().satisfies(death -> {
            assertThat(String.valueOf(death.get("queue"))).isEqualTo(TicketNotificationRabbitConfig.QUEUE);
            assertThat(String.valueOf(death.get("reason"))).isEqualTo("rejected");
        });
        verify(notifications, times(3)).store(event);
        assertThat(inboxCount(event.eventId())).isZero();
    }

    private void haltRelayBeforeCommit(Path processDirectory, String eventId) throws Exception {
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        Path arguments = processDirectory.resolve("relay.args");
        // An argument file also works when Maven expands the classpath beyond Windows's command-line limit.
        String classpath = System.getProperty("java.class.path").replace("\\", "\\\\").replace("\"", "\\\"");
        Files.writeString(arguments, "-cp\n\"" + classpath + "\"\n");
        Path log = processDirectory.resolve("relay.log");
        var builder = new ProcessBuilder(java.toString(), "@" + arguments, TicketNotificationRelayProcess.class.getName(),
                MYSQL.getJdbcUrl(), MYSQL.getUsername(), RABBIT.getHost(), Integer.toString(RABBIT.getAmqpPort()),
                RABBIT.getAdminUsername(), eventId).redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().put("TEST_MYSQL_PASSWORD", MYSQL.getPassword());
        builder.environment().put("TEST_RABBITMQ_PASSWORD", RABBIT.getAdminPassword());
        var process = builder.start();
        try {
            boolean exited = process.waitFor(30, SECONDS);
            String output = Files.readString(log);
            assertThat(exited).as("relay exit timed out: %s", output).isTrue();
            assertThat(process.exitValue()).as("relay output: %s", output).isEqualTo(TicketNotificationRelayProcess.CRASH_EXIT_CODE);
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly().waitFor(5, SECONDS);
            }
        }
    }

    private String createOpenTicket() {
        String ticketNo = newTicketNumber();
        jdbc.update("""
                INSERT INTO service_ticket (ticket_no, order_no, user_id, ticket_type, reason)
                VALUES (?, 'ORD-2026001', ?, 'REFUND', 'Original request')
                """, ticketNo, USER);
        return ticketNo;
    }

    private String ticketStatus(String ticketNo) {
        return jdbc.queryForObject("SELECT status FROM service_ticket WHERE ticket_no = ?", String.class, ticketNo);
    }

    private long outboxCount(String ticketNo) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM ticket_notification_outbox WHERE ticket_no = ?",
                Long.class, ticketNo);
    }

    private long inboxCount(String eventId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM service_notification WHERE event_id = ?", Long.class, eventId);
    }

    private String approveNewTicketAndReadEventId() {
        String ticketNo = createOpenTicket();
        reviews.review(ticketNo, REVIEWER, Decision.APPROVED, REASON);
        return jdbc.queryForObject("SELECT event_id FROM ticket_notification_outbox WHERE ticket_no = ?",
                String.class, ticketNo);
    }

    private double pendingAgeSeconds(String eventId) {
        return jdbc.queryForObject("""
                SELECT TIMESTAMPDIFF(MICROSECOND, created_at, CURRENT_TIMESTAMP(6))
                FROM ticket_notification_outbox WHERE event_id = ? AND published_at IS NULL
                """, Long.class, eventId) / 1_000_000.0;
    }

    private static void controlRabbit(String command) throws IOException, InterruptedException {
        var result = RABBIT.execInContainer("rabbitmqctl", command);
        assertThat(result.getExitCode()).as("rabbitmqctl %s: %s %s", command, result.getStdout(), result.getStderr())
                .isZero();
    }

    private static TicketReviewedEvent newEvent() {
        return new TicketReviewedEvent(UUID.randomUUID().toString(), newTicketNumber(), USER, "APPROVED", REASON);
    }

    private static String newTicketNumber() {
        return "TKT-IT-" + UUID.randomUUID().toString().substring(0, 18);
    }

    private void send(TicketReviewedEvent event) throws Exception {
        var request = MessageBuilder.withBody(json.writeValueAsBytes(event))
                .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                .setMessageId(event.eventId())
                .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                .build();
        var confirmation = new CorrelationData();
        rabbit.send(TicketNotificationRabbitConfig.EXCHANGE, TicketNotificationRabbitConfig.ROUTING_KEY,
                request, confirmation);
        assertThat(confirmation.getFuture().get(5, SECONDS).isAck()).isTrue();
        assertThat(confirmation.getReturned()).isNull();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @MapperScan(basePackageClasses = ServiceTicketMapper.class)
    @ComponentScan(basePackageClasses = TicketNotificationOutbox.class)
    @Import({MyBatisPlusConfig.class, TicketReviewService.class})
    @ImportAutoConfiguration({DataSourceAutoConfiguration.class, DataSourceTransactionManagerAutoConfiguration.class,
            JdbcTemplateAutoConfiguration.class, SqlInitializationAutoConfiguration.class, JacksonAutoConfiguration.class,
            MybatisPlusAutoConfiguration.class, RabbitAutoConfiguration.class, MetricsAutoConfiguration.class,
            SimpleMetricsExportAutoConfiguration.class})
    static class Config {
    }
}
