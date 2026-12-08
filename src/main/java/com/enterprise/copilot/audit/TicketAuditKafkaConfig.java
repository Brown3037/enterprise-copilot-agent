package com.enterprise.copilot.audit;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "copilot.audit.kafka.enabled", havingValue = "true")
class TicketAuditKafkaConfig {
    @Bean
    NewTopic ticketAuditTopic(@Value("${copilot.audit.kafka.topic}") String topic) {
        return TopicBuilder.name(topic).partitions(3).build();
    }

    @Bean(defaultCandidate = false)
    ThreadPoolTaskScheduler auditKafkaScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("ticket-audit-kafka-");
        return scheduler;
    }
}
