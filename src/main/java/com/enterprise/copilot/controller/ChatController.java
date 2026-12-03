package com.enterprise.copilot.controller;

import com.enterprise.copilot.agent.MultiAgentOrchestratorService;
import com.enterprise.copilot.agent.dto.MultiAgentResponse;
import com.enterprise.copilot.common.IdempotencyKeys;
import com.enterprise.copilot.common.Result;
import com.enterprise.copilot.dto.ChatRequest;
import com.enterprise.copilot.dto.ChatRequest.FeedbackTurn;
import com.enterprise.copilot.memory.RedisChatMemory;
import com.enterprise.copilot.service.CopilotChatService;
import com.enterprise.copilot.service.LangGraphBridgeService;
import com.enterprise.copilot.service.LangGraphBridgeService.WorkflowResponse;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

import java.security.Principal;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

@RestController
@RequestMapping("/api/chat")
@RequiredArgsConstructor
public class ChatController {

    static final String SSE_FIRST_PAYLOAD = "copilot.chat.sse.first.payload";
    static final String TURN_HEADER = "X-Copilot-Turn-Id";

    private final CopilotChatService copilotChatService;
    private final RedisChatMemory memory;
    private final MultiAgentOrchestratorService multiAgentOrchestratorService;
    private final LangGraphBridgeService langGraphBridgeService;
    private final MeterRegistry meters;

    @PostMapping
    public Result<String> chat(@Valid @RequestBody ChatRequest request, Principal principal,
                               HttpServletResponse response) {
        return Result.success(copilotChatService.chatSync(prepareTurn(request, principal, response, "sync")));
    }

    @PostMapping("/multi-agent")
    public Result<MultiAgentResponse> multiAgentChat(@Valid @RequestBody ChatRequest request, Principal principal,
                                                      HttpServletResponse response) {
        return Result.success(multiAgentOrchestratorService.processWithMultiAgent(
                prepareTurn(request, principal, response, "multi-agent")));
    }

    @PostMapping("/langgraph")
    public Result<WorkflowResponse> langGraphChat(@Valid @RequestBody ChatRequest request, Principal principal,
                                                  HttpServletResponse response,
                                                  @RequestHeader(name = IdempotencyKeys.HEADER, required = false)
                                                  String idempotencyKey) {
        ChatRequest authenticated = prepareTurn(request, principal, response, "langgraph");
        return Result.success(idempotencyKey == null
                ? langGraphBridgeService.delegateToLangGraph(authenticated)
                : langGraphBridgeService.delegateToLangGraph(authenticated, idempotencyKey));
    }

    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<String> streamChat(@Valid @RequestBody ChatRequest request, Principal principal,
                                   HttpServletResponse response) {
        var sample = Timer.start(meters);
        var firstPayloadRecorded = new AtomicBoolean();
        // MVC writes `data:` directly. Pad each line so SSE parsing preserves model whitespace.
        return copilotChatService.chatStream(prepareTurn(request, principal, response, "stream"))
                .doOnNext(chunk -> {
                    if (!firstPayloadRecorded.get() && !chunk.isBlank()
                            && firstPayloadRecorded.compareAndSet(false, true)) {
                        sample.stop(meters.timer(SSE_FIRST_PAYLOAD));
                    }
                })
                .map(chunk -> " " + chunk.replace("\n", "\n "));
    }

    @DeleteMapping("/memory/{sessionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void clearMemory(@PathVariable @NotBlank @Size(max = 64) String sessionId,
                            Principal principal) {
        memory.clear(RedisChatMemory.conversationId(principal.getName(), sessionId));
    }

    private static ChatRequest prepareTurn(ChatRequest request, Principal principal, HttpServletResponse response,
                                           String mode) {
        request.setUserId(principal.getName());
        var turn = new FeedbackTurn(UUID.randomUUID(), mode);
        request.setFeedbackTurn(turn);
        response.setHeader(TURN_HEADER, turn.id().toString());
        return request;
    }
}
