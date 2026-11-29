package com.enterprise.copilot.notification;

import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.retry.MessageRecoverer;
import org.springframework.amqp.rabbit.retry.RejectAndDontRequeueRecoverer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class TicketNotificationRabbitConfig {

    public static final String EXCHANGE = "copilot.ticket.events";
    public static final String ROUTING_KEY = "ticket.reviewed";
    public static final String QUEUE = "copilot.ticket.notifications";
    public static final String DEAD_LETTER_EXCHANGE = "copilot.ticket.events.dlx";
    public static final String DEAD_LETTER_ROUTING_KEY = "ticket.reviewed.failed";
    public static final String DEAD_LETTER_QUEUE = "copilot.ticket.notifications.dlq";

    @Bean
    Declarables ticketNotificationTopology() {
        var ticketEvents = new DirectExchange(EXCHANGE);
        var deadLetterEvents = new DirectExchange(DEAD_LETTER_EXCHANGE);
        var notifications = QueueBuilder.durable(QUEUE)
                .deadLetterExchange(DEAD_LETTER_EXCHANGE)
                .deadLetterRoutingKey(DEAD_LETTER_ROUTING_KEY)
                .build();
        var deadLetters = QueueBuilder.durable(DEAD_LETTER_QUEUE).build();
        return new Declarables(ticketEvents, deadLetterEvents, notifications, deadLetters,
                BindingBuilder.bind(notifications).to(ticketEvents).with(ROUTING_KEY),
                BindingBuilder.bind(deadLetters).to(deadLetterEvents).with(DEAD_LETTER_ROUTING_KEY));
    }

    @Bean
    MessageRecoverer ticketNotificationMessageRecoverer() {
        return new RejectAndDontRequeueRecoverer();
    }
}
