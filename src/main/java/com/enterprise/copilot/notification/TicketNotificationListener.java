package com.enterprise.copilot.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import java.io.IOException;

@Component
@RequiredArgsConstructor
public class TicketNotificationListener {

    private final ObjectMapper json;
    private final TicketNotificationService notifications;

    @RabbitListener(queues = TicketNotificationRabbitConfig.QUEUE)
    public void receive(Message message) throws IOException {
        var event = json.readValue(message.getBody(), TicketReviewedEvent.class);
        if (event == null) {
            throw new IllegalArgumentException("工单通知事件不能为空");
        }
        notifications.store(event);
    }
}
