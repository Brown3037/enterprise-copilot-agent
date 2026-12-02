package com.enterprise.copilot.notification;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.TimeGauge;
import io.micrometer.core.instrument.binder.MeterBinder;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

@Component
@RequiredArgsConstructor
public class TicketNotificationOutboxMetrics implements MeterBinder {

    private final JdbcTemplate jdbc;

    @Override
    public void bindTo(MeterRegistry registry) {
        Gauge.builder("copilot.ticket.outbox.pending", jdbc, template -> template.queryForObject("""
                        SELECT COUNT(*) FROM ticket_notification_outbox WHERE published_at IS NULL
                        """, Long.class))
                .description("Unpublished ticket notification events, including events waiting for retry")
                .register(registry);
        TimeGauge.builder("copilot.ticket.outbox.oldest.pending.age", jdbc, TimeUnit.MICROSECONDS,
                        template -> template.queryForObject("""
                                SELECT COALESCE(GREATEST(0,
                                    TIMESTAMPDIFF(MICROSECOND, MIN(created_at), CURRENT_TIMESTAMP(6))), 0)
                                FROM ticket_notification_outbox WHERE published_at IS NULL
                                """, Long.class))
                .description("Time since the oldest unpublished ticket notification event was created")
                .register(registry);
    }
}
