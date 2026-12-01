package com.enterprise.copilot.service;

import com.enterprise.copilot.notification.TicketNotificationOutbox;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

/** Runs the real outbox relay in a JVM that the integration test can lose independently. */
final class TicketNotificationRelayProcess {

    static final int CRASH_EXIT_CODE = 86;

    public static void main(String[] args) {
        String eventId = args[5];
        var dataSource = new DriverManagerDataSource(args[0], args[1], System.getenv("TEST_MYSQL_PASSWORD"));
        var jdbc = new JdbcTemplate(dataSource);
        var transactionManager = new JdbcTransactionManager(dataSource) {
            @Override
            protected void doCommit(DefaultTransactionStatus status) {
                long marked = jdbc.queryForObject("""
                        SELECT COUNT(*) FROM ticket_notification_outbox
                        WHERE event_id = ? AND published_at IS NOT NULL AND publish_attempts = 1
                        """, Long.class, eventId);
                if (marked != 1) {
                    throw new IllegalStateException("Expected the confirmed event to be marked before commit: " + eventId);
                }
                // The production relay has received the confirm and written published_at, but has not committed.
                Runtime.getRuntime().halt(CRASH_EXIT_CODE);
            }
        };
        var connection = new CachingConnectionFactory(args[2], Integer.parseInt(args[3]));
        connection.setUsername(args[4]);
        connection.setPassword(System.getenv("TEST_RABBITMQ_PASSWORD"));
        connection.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        connection.setPublisherReturns(true);
        var rabbit = new RabbitTemplate(connection);
        rabbit.setMandatory(true);
        try {
            new TicketNotificationOutbox(jdbc, rabbit, new ObjectMapper(), transactionManager).publishNext();
            throw new IllegalStateException("Relay returned without reaching the commit boundary");
        } finally {
            connection.destroy();
        }
    }
}
