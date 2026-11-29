package com.enterprise.copilot.context;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.util.StringUtils;

import java.util.LinkedHashSet;

public final class ToolTraceContext {

    public static final String CONTEXT_KEY = "copilotToolTrace";

    private final String userId;
    private final boolean humanHandoffRequested;
    private final TicketSubmissionIntent ticketSubmission;
    private final LinkedHashSet<String> toolNames = new LinkedHashSet<>();
    private boolean finished;

    public ToolTraceContext(String userId, String currentMessage) {
        this.userId = userId;
        String message = currentMessage == null ? "" : ChatIntentText.normalize(currentMessage);
        this.humanHandoffRequested = HumanHandoffIntent.isRequested(message);
        this.ticketSubmission = TicketSubmissionIntent.fromNormalized(message);
    }

    public boolean isHumanHandoffRequested() {
        return humanHandoffRequested;
    }

    public static String beginToolCall(ToolContext toolContext, String toolName) {
        ToolTraceContext trace = from(toolContext);
        return trace == null ? null : trace.record(toolName);
    }

    public static boolean allowsTicketSubmission(ToolContext toolContext, String orderNo, String type) {
        ToolTraceContext trace = from(toolContext);
        return trace != null && !trace.humanHandoffRequested && trace.ticketSubmission.allows(orderNo, type);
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
