package com.enterprise.copilot.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Slf4j
@Service
@ConditionalOnProperty(name = "copilot.audit.kafka.enabled", havingValue = "true")
public class TicketAuditOutbox {
    private static final int BATCH_SIZE = 10;
    private static final int ACK_TIMEOUT_SECONDS = 10;
    private static final int MAX_BACKOFF_SECONDS = 60;

    private final JdbcTemplate jdbc;
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper json;
    private final String topic;
    private final TransactionTemplate relayTransaction;

    public TicketAuditOutbox(JdbcTemplate jdbc, KafkaTemplate<String, String> kafka, ObjectMapper json,
                            PlatformTransactionManager transactionManager,
                            @Value("${copilot.audit.kafka.topic}") String topic) {
        this.jdbc = jdbc;
        this.kafka = kafka;
        this.json = json;
        this.topic = topic;
        this.relayTransaction = new TransactionTemplate(transactionManager);
        relayTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        relayTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(TicketAuditEvent event) {
        try {
            jdbc.update("""
                    INSERT INTO ticket_audit_outbox (event_id, ticket_no, payload)
                    VALUES (?, ?, ?)
                    """, event.eventId(), event.ticketNo(), json.writeValueAsString(event));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("无法序列化工单审核事件", exception);
        }
    }

    @Scheduled(scheduler = "auditKafkaScheduler", fixedDelayString = "${copilot.audit.kafka.poll-interval-ms:1000}",
            initialDelayString = "${copilot.audit.kafka.poll-interval-ms:1000}")
    public void publishPending() {
        for (int index = 0; index < BATCH_SIZE; index++) {
            if (!publishNext()) {
                return;
            }
        }
    }

    public boolean publishNext() {
        return Boolean.TRUE.equals(relayTransaction.execute(status -> publishDueEvent()));
    }

    private boolean publishDueEvent() {
        var pending = jdbc.query("""
                SELECT event_id, ticket_no, payload, publish_attempts
                FROM ticket_audit_outbox
                WHERE published_at IS NULL AND next_attempt_at <= CURRENT_TIMESTAMP(6)
                ORDER BY next_attempt_at, created_at, event_id
                LIMIT 1 FOR UPDATE SKIP LOCKED
                """, (row, index) -> new PendingEvent(row.getString("event_id"), row.getString("ticket_no"),
                row.getString("payload"), row.getInt("publish_attempts")));
        if (pending.isEmpty()) {
            return false;
        }
        var event = pending.getFirst();
        try {
            kafka.send(topic, event.ticketNo(), event.payload()).get(ACK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (KafkaException | org.apache.kafka.common.KafkaException | ExecutionException | TimeoutException exception) {
            defer(event, exception);
            return true;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("工单审核事件发布已中断", exception);
        }
        // If the process exits after the broker acknowledgment, retries keep the same event ID.
        jdbc.update("""
                UPDATE ticket_audit_outbox
                SET published_at = CURRENT_TIMESTAMP(6), publish_attempts = publish_attempts + 1
                WHERE event_id = ?
                """, event.id());
        return true;
    }

    private void defer(PendingEvent event, Exception exception) {
        int delaySeconds = Math.min(MAX_BACKOFF_SECONDS, 1 << Math.min(6, event.publishAttempts()));
        jdbc.update("""
                UPDATE ticket_audit_outbox
                SET next_attempt_at = TIMESTAMPADD(SECOND, ?, CURRENT_TIMESTAMP(6)),
                    publish_attempts = publish_attempts + 1
                WHERE event_id = ?
                """, delaySeconds, event.id());
        log.warn("工单审核事件发布失败 | eventId={} attempt={} retryInSeconds={} error={}",
                event.id(), event.publishAttempts() + 1, delaySeconds, exception.getClass().getSimpleName());
    }

    private record PendingEvent(String id, String ticketNo, String payload, int publishAttempts) {
    }
}
