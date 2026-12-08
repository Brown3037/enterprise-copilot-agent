package com.enterprise.copilot.audit.report;

import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Repository
class TicketReviewAuditStore {

    private final EntityManager entities;

    TicketReviewAuditStore(EntityManager entities) {
        this.entities = entities;
    }

    @Transactional
    void insert(TicketReviewAudit audit) {
        entities.persist(audit);
        entities.flush();
    }

    @Transactional(readOnly = true)
    Optional<TicketReviewAudit> find(String eventId) {
        return Optional.ofNullable(entities.find(TicketReviewAudit.class, eventId));
    }
}
