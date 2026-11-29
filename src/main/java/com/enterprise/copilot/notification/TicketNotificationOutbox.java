package com.enterprise.copilot.notification;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static com.enterprise.copilot.notification.TicketNotificationRabbitConfig.EXCHANGE;
import static com.enterprise.copilot.notification.TicketNotificationRabbitConfig.ROUTING_KEY;

@Slf4j
@Service
public class TicketNotificationOutbox {

    private static final int BATCH_SIZE = 10;
    private static final int CONFIRM_TIMEOUT_SECONDS = 3;
    private static final int MAX_BACKOFF_SECONDS = 60;

    private final JdbcTemplate jdbc;
    private final RabbitTemplate rabbit;
    private final ObjectMapper json;
    private final TransactionTemplate relayTransaction;

    public TicketNotificationOutbox(JdbcTemplate jdbc, RabbitTemplate rabbit, ObjectMapper json,
                                    PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.rabbit = rabbit;
        this.json = json;
        this.relayTransaction = new TransactionTemplate(transactionManager);
        relayTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        relayTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(TicketReviewedEvent event) {
        try {
            jdbc.update("""
                    INSERT INTO ticket_notification_outbox (event_id, ticket_no, payload)
                    VALUES (?, ?, ?)
                    """, event.eventId(), event.ticketNo(), json.writeValueAsString(event));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("无法序列化工单通知事件", exception);
        }
    }

    @Scheduled(fixedDelayString = "${copilot.notifications.poll-interval-ms:1000}",
            initialDelayString = "${copilot.notifications.poll-interval-ms:1000}")
    public void publishPending() {
        for (int published = 0; published < BATCH_SIZE; published++) {
            if (!publishNext()) {
                return;
            }
        }
    }

    public boolean publishNext() {
        return Boolean.TRUE.equals(relayTransaction.execute(status -> publishDueEvent()));
    }

    private boolean publishDueEvent() {
        var dueEvents = jdbc.query("""
                SELECT event_id, payload, publish_attempts
                FROM ticket_notification_outbox
                WHERE published_at IS NULL AND next_attempt_at <= CURRENT_TIMESTAMP(6)
                ORDER BY next_attempt_at, created_at, event_id
                LIMIT 1 FOR UPDATE SKIP LOCKED
                """, (row, index) -> new PendingEvent(row.getString("event_id"), row.getString("payload"),
                row.getInt("publish_attempts")));
        if (dueEvents.isEmpty()) {
            return false;
        }
        var event = dueEvents.getFirst();
        try {
            publishAndConfirm(event);
        } catch (AmqpException | ExecutionException | TimeoutException exception) {
            defer(event, exception);
            return true;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("工单通知发布已中断", exception);
        }
        jdbc.update("""
                UPDATE ticket_notification_outbox
                SET published_at = CURRENT_TIMESTAMP(6), publish_attempts = publish_attempts + 1
                WHERE event_id = ?
                """, event.id());
        return true;
    }

    private void publishAndConfirm(PendingEvent event) throws InterruptedException, ExecutionException, TimeoutException {
        var message = MessageBuilder.withBody(event.payload().getBytes(StandardCharsets.UTF_8))
                .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                .setContentEncoding(StandardCharsets.UTF_8.name())
                .setMessageId(event.id())
                .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                .build();
        var connectionFactory = rabbit.getConnectionFactory();
        if (!connectionFactory.isPublisherConfirms() || !connectionFactory.isPublisherReturns()
                || !Boolean.TRUE.equals(rabbit.isMandatoryFor(message))) {
            throw new AmqpException("RabbitMQ 工单通知需要启用关联确认和强制路由返回");
        }
        // Correlation is per attempt, while the message ID stays stable across retries.
        var correlation = new CorrelationData(UUID.randomUUID().toString());
        rabbit.send(EXCHANGE, ROUTING_KEY, message, correlation);
        var confirm = correlation.getFuture().get(CONFIRM_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        // Spring AMQP populates returned messages before completing the confirm future.
        if (!confirm.isAck() || correlation.getReturned() != null) {
            throw new AmqpException("工单通知消息未被 RabbitMQ 确认或无法路由");
        }
    }

    private void defer(PendingEvent event, Exception exception) {
        int delaySeconds = Math.min(MAX_BACKOFF_SECONDS, 1 << Math.min(6, event.attempts()));
        jdbc.update("""
                UPDATE ticket_notification_outbox
                SET publish_attempts = publish_attempts + 1,
                    next_attempt_at = TIMESTAMPADD(SECOND, ?, CURRENT_TIMESTAMP(6))
                WHERE event_id = ?
                """, delaySeconds, event.id());
        log.warn("工单通知发布失败 | eventId={} attempt={} retryInSeconds={} error={}",
                event.id(), event.attempts() + 1, delaySeconds, exception.getClass().getSimpleName());
    }

    private record PendingEvent(String id, String payload, int attempts) {
    }
}
