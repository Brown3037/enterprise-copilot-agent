package com.enterprise.copilot.audit.report;

import com.enterprise.copilot.audit.event.InvalidAuditEventException;
import com.enterprise.copilot.audit.event.TicketReviewedAuditEvent;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

@Service
public class TicketReviewAuditIngestor {

    private final TicketReviewAuditStore store;

    TicketReviewAuditIngestor(TicketReviewAuditStore store) {
        this.store = store;
    }

    public void record(TicketReviewedAuditEvent event) {
        try {
            store.insert(new TicketReviewAudit(event));
        } catch (DataIntegrityViolationException duplicate) {
            // The failed insert has rolled back before this read. The database key arbitrates concurrent deliveries.
            var existing = store.find(event.eventId()).orElseThrow(() -> duplicate);
            if (!existing.matches(event)) {
                throw new InvalidAuditEventException("Conflicting payload for an existing audit event ID");
            }
        }
    }
}
