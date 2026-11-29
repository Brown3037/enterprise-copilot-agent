package com.enterprise.copilot.controller;

import com.enterprise.copilot.dto.ChatRequest;
import com.enterprise.copilot.service.CopilotChatService;
import io.micrometer.core.instrument.MockClock;
import io.micrometer.core.instrument.simple.SimpleConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ChatControllerMetricsTest {

    private final MockClock clock = new MockClock();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry(SimpleConfig.DEFAULT, clock);
    private final CopilotChatService chat = mock(CopilotChatService.class);
    private final ChatController controller = new ChatController(chat, null, null, null, meters);

    @Test
    void recordsOnlyTheFirstNonblankPayloadAndPreservesAllStreamChunks() {
        when(chat.chatStream(any())).thenReturn(Flux.just(" \n", "First", "Second")
                .doOnNext(chunk -> clock.add(Duration.ofMillis(10))));

        assertThat(controller.streamChat(new ChatRequest(), () -> "U1001").collectList().block())
                .containsExactly("  \n ", " First", " Second");

        var firstPayload = meters.get(ChatController.SSE_FIRST_PAYLOAD).timer();
        assertThat(firstPayload.count()).isEqualTo(1);
        assertThat(firstPayload.totalTime(TimeUnit.MILLISECONDS)).isEqualTo(20);
    }

    @Test
    void omitsFirstPayloadTimingWhenTheStreamHasOnlyWhitespace() {
        when(chat.chatStream(any())).thenReturn(Flux.just(" ", "\n"));

        controller.streamChat(new ChatRequest(), () -> "U1001").blockLast();

        assertThat(meters.find(ChatController.SSE_FIRST_PAYLOAD).timer()).isNull();
    }
}
