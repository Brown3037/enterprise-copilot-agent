package com.enterprise.copilot.audit.event;

public class InvalidAuditEventException extends RuntimeException {

    public InvalidAuditEventException(String message) {
        super(message);
    }

    public InvalidAuditEventException(Throwable cause) {
        super("Invalid audit event payload", cause);
    }
}
