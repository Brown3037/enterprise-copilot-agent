package com.enterprise.copilot.audit.event;

import com.enterprise.copilot.audit.report.TicketReviewAuditIngestor;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
class TicketReviewedAuditListener {

    private final TicketReviewAuditIngestor ingestor;
    private final ObjectReader events;

    TicketReviewedAuditListener(TicketReviewAuditIngestor ingestor, ObjectMapper json) {
        this.ingestor = ingestor;
        this.events = json.readerFor(TicketReviewedAuditEvent.class)
                .with(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                        DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES,
                        DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                        DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
    }

    @KafkaListener(id = "ticket-review-audit", idIsGroup = false, topics = "${copilot.audit.kafka.topic}")
    void onReview(ConsumerRecord<String, String> record) {
        if (record.value() == null) {
            throw new InvalidAuditEventException("Missing audit event payload");
        }
        TicketReviewedAuditEvent event;
        try {
            event = events.readValue(record.value());
        } catch (JsonProcessingException error) {
            throw new InvalidAuditEventException(error);
        }
        if (event == null || !event.ticketNo().equals(record.key())) {
            throw new InvalidAuditEventException("Audit event key does not match its ticket number");
        }
        ingestor.record(event);
    }
}
