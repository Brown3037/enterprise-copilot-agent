package com.enterprise.copilot.context;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.util.StringUtils;

import java.util.LinkedHashSet;

public final class ToolTraceContext {

    public static final String CONTEXT_KEY = "copilotToolTrace";

    private final String userId;
    private final TicketSubmissionIntent ticketSubmission;
    private final LinkedHashSet<String> toolNames = new LinkedHashSet<>();
    private boolean finished;

    public ToolTraceContext(String userId, String currentMessage) {
        this.userId = userId;
        this.ticketSubmission = TicketSubmissionIntent.from(currentMessage);
    }

    public static String beginToolCall(ToolContext toolContext, String toolName) {
        ToolTraceContext trace = from(toolContext);
        return trace == null ? null : trace.record(toolName);
    }

    public static boolean allowsTicketSubmission(ToolContext toolContext, String orderNo, String type) {
        ToolTraceContext trace = from(toolContext);
        return trace != null && trace.ticketSubmission.allows(orderNo, type);
    }

    private static ToolTraceContext from(ToolContext toolContext) {
        return toolContext != null && toolContext.getContext().get(CONTEXT_KEY) instanceof ToolTraceContext trace
                ? trace : null;
    }

    private synchronized String record(String toolName) {
        if (finished) {
            return null;
        }
        toolNames.add(toolName);
        return StringUtils.hasText(userId) ? userId : null;
    }

    public synchronized String finishAndGetTools() {
        finished = true;
        return peekTools();
    }

    public synchronized String peekTools() {
        return toolNames.isEmpty() ? "NONE" : String.join(",", toolNames);
    }
}
