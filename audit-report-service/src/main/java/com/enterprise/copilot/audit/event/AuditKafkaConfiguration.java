package com.enterprise.copilot.audit.event;

import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

@Configuration(proxyBeanMethods = false)
class AuditKafkaConfiguration {

    private static final String DEAD_LETTER_SUFFIX = ".DLT";
    private static final int PARTITIONS = 3;

    @Bean
    KafkaAdmin.NewTopics auditTopics(@Value("${copilot.audit.kafka.topic}") String topic) {
        return new KafkaAdmin.NewTopics(
                TopicBuilder.name(topic).partitions(PARTITIONS).build(),
                TopicBuilder.name(topic + DEAD_LETTER_SUFFIX).partitions(PARTITIONS).build()
        );
    }

    @Bean
    DefaultErrorHandler auditKafkaErrorHandler(KafkaTemplate<String, String> kafka) {
        var deadLetter = new DeadLetterPublishingRecoverer(kafka,
                (record, error) -> new TopicPartition(record.topic() + DEAD_LETTER_SUFFIX, record.partition()));
        deadLetter.setFailIfSendResultIsError(true);
        // Preserve source offsets while Oracle is unavailable. Invalid events can move to the DLT.
        var handler = new DefaultErrorHandler(deadLetter, new FixedBackOff(2000, FixedBackOff.UNLIMITED_ATTEMPTS));
        handler.addNotRetryableExceptions(InvalidAuditEventException.class);
        return handler;
    }
}
