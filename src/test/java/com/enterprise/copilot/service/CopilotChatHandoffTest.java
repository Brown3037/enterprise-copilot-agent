package com.enterprise.copilot.service;

import com.enterprise.copilot.config.RagConfig;
import com.enterprise.copilot.dto.ChatRequest;
import com.enterprise.copilot.entity.ChatAuditLog;
import com.enterprise.copilot.mapper.BizOrderMapper;
import com.enterprise.copilot.mapper.ChatAuditLogMapper;
import com.enterprise.copilot.memory.CustomerContinuityService;
import com.enterprise.copilot.security.PromptGuardrailService;
import com.enterprise.copilot.security.RateLimitExceededException;
import com.enterprise.copilot.security.RedisRateLimiter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class CopilotChatHandoffTest {

    private static final String USER = "U1001";
    private static final String H03 = "请先查看订单 ORD-2026001 的云服务器状态，然后直接转人工，不要提交工单。";

    private final ChatClient model = mock(ChatClient.class);
    private final KnowledgeBaseService knowledge = mock(KnowledgeBaseService.class);
    private final RedisRateLimiter limiter = mock(RedisRateLimiter.class);
    private final ChatAuditLogMapper logs = mock(ChatAuditLogMapper.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final CustomerContinuityService continuity = new CustomerContinuityService(jdbc);
    private final CopilotChatService offlineChat = chatService("sk-placeholder");

    @Test
    void h03ReturnsHumanSupportGuidanceWithoutCallingTheModel() {
        ChatRequest request = request(H03);

        String reply = offlineChat.chatSync(request);

        assertHandoff(request, reply);
    }

    @Test
    void h03StreamsTheSameGuidanceWithoutCallingTheModel() {
        ChatRequest request = request(H03);

        String reply = offlineChat.chatStream(request).single().block(Duration.ofSeconds(5));

        assertHandoff(request, reply);
    }

    @Test
    void explicitHandoffTakesPrecedenceOverAnEarlierRequestToSubmit() {
        ChatRequest request = request("请为订单 ORD-2026001 提交退款申请。然后直接转人工。原因是项目取消。");

        String reply = offlineChat.chatSync(request);

        assertHandoff(request, reply);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "请转接人工客服。",
            "我需要联系人工客服。",
            "可以帮我转人工吗？",
            "请先查看订单 ORD-2026001 的云服务器状态然后直接转人工。"
    })
    void directHandoffWordingReturnsGuidance(String message) {
        ChatRequest request = request(message);

        assertHandoff(request, offlineChat.chatSync(request));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "不用转人工，我想查看订单 ORD-2026001。",
            "请解释“请转人工”这句话的意思。",
            "请问怎么转人工？",
            "如果订单查不到，直接转人工。",
            "请转人工。还是先不要转人工。"
    })
    void nonHandoffRequestsKeepTheOrdinaryChatPath(String message) {
        ChatClient.ChatClientRequestSpec prompt = mock(ChatClient.ChatClientRequestSpec.class, RETURNS_SELF);
        ChatClient.CallResponseSpec call = mock(ChatClient.CallResponseSpec.class);
        when(model.prompt()).thenReturn(prompt);
        when(prompt.call()).thenReturn(call);
        when(call.content()).thenReturn("模型按常规流程回答。");
        when(knowledge.buildRagContext(message, USER))
                .thenReturn(new KnowledgeBaseService.PolicyContext(false, ""));

        String reply = chatService("test-model-key").chatSync(request(message));

        assertThat(reply).isEqualTo("模型按常规流程回答。");
        verify(limiter).acquire(USER);
    }

    @Test
    void explicitHandoffStillRespectsRateLimiting() {
        doThrow(new RateLimitExceededException(10)).when(limiter).acquire(USER);

        assertThatThrownBy(() -> offlineChat.chatSync(request(H03)))
                .isInstanceOf(RateLimitExceededException.class);

        verifyNoInteractions(model, knowledge, logs);
    }

    @Test
    void updatesTheCustomerProfileBeforeRequiringAnOnlineModel() {
        String reply = offlineChat.chatSync(request("以后请简短回答。"));

        assertThat(reply).isEqualTo("已记住你的售后答复偏好：简短回答。");
        verify(limiter).acquire(USER);
        verifyNoInteractions(model, knowledge);
    }

    @Test
    void appliesSavedFormatAlongsidePolicyWithoutChangingTheUserMessage() throws Exception {
        String message = "如何申请退款？";
        String evidence = "[CLOUD-PENDING-REFUND] 待发货云服务器可登记退款申请。";
        ResultSet profile = mock(ResultSet.class);
        when(profile.getString("reply_style")).thenReturn("STEPS");
        when(jdbc.query(contains("SELECT reply_style"), ArgumentMatchers.<RowMapper<Object>>any(),
                eq(USER.getBytes(StandardCharsets.UTF_8))))
                .thenAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(profile, 0)));
        when(knowledge.buildRagContext(message, USER)).thenReturn(new KnowledgeBaseService.PolicyContext(false, evidence));
        var prompt = mock(ChatClient.ChatClientRequestSpec.class, RETURNS_SELF);
        var call = mock(ChatClient.CallResponseSpec.class);
        when(model.prompt()).thenReturn(prompt);
        when(prompt.call()).thenReturn(call);
        when(call.content()).thenReturn("1. 核对订单状态。2. 提交退款申请。");

        var request = request(message);
        request.setSessionId("a-different-session");
        assertThat(chatService("test-model-key").chatSync(request)).isEqualTo("1. 核对订单状态。2. 提交退款申请。");
        verify(prompt).user(message);
        var system = ArgumentCaptor.forClass(String.class);
        verify(prompt).system(system.capture());
        assertThat(system.getValue()).contains(evidence, "使用编号步骤", "不能改变政策、用户授权或业务结论");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void relatedInvoiceClauseWithoutTheTaxRateReturnsHandoffBeforeModelUse(boolean stream, @TempDir Path cache) {
        var config = new RagConfig();
        var corpus = new PolicyCorpus(new ClassPathResource("docs/after_sales_policy.md"), cache,
                config.policyTextSplitter(), config.knowledgeEmbedding("", "", "", ""));
        corpus.reload();
        var realKnowledge = new KnowledgeBaseService(corpus, mock(BizOrderMapper.class));
        var requests = new ChatRequestSupport(logs, limiter, new PromptGuardrailService(), "sk-placeholder");
        var chat = new CopilotChatService(model, realKnowledge, requests, continuity);
        var request = request("软件订阅开具电子专用发票时，适用的税率是多少？");
        assertThat(realKnowledge.retrievePolicyCandidates(request.getMessage())).anySatisfy(hit ->
                assertThat(hit.metadata().get("clause")).isEqualTo("CLOUD-SUBSCRIPTION-INVOICE"));

        String reply = stream ? chat.chatStream(request).single().block(Duration.ofSeconds(5)) : chat.chatSync(request);

        assertThat(reply).isEqualTo(KnowledgeBaseService.NO_POLICY_EVIDENCE);
        verifyNoInteractions(model);
        verify(limiter).acquire(USER);
        var audit = ArgumentCaptor.forClass(ChatAuditLog.class);
        verify(logs).insert(audit.capture());
        assertThat(audit.getValue().getAssistantReply()).isEqualTo(reply);
        assertThat(audit.getValue().getToolsInvoked()).isEqualTo("NONE");
    }

    private void assertHandoff(ChatRequest request, String reply) {
        assertThat(reply).contains("联系人工客服", "订单号", "问题描述", "未创建工单");
        verifyNoInteractions(model, knowledge);
        verify(limiter).acquire(USER);
        var audit = ArgumentCaptor.forClass(ChatAuditLog.class);
        verify(logs).insert(audit.capture());
        assertThat(audit.getValue().getUserMessage()).isEqualTo(request.getMessage());
        assertThat(audit.getValue().getAssistantReply()).isEqualTo(reply);
        assertThat(audit.getValue().getToolsInvoked()).isEqualTo("NONE");
    }

    private CopilotChatService chatService(String apiKey) {
        var requests = new ChatRequestSupport(logs, limiter, new PromptGuardrailService(), apiKey);
        return new CopilotChatService(model, knowledge, requests, continuity);
    }

    private static ChatRequest request(String message) {
        var request = new ChatRequest();
        request.setSessionId("handoff-test");
        request.setUserId(USER);
        request.setMessage(message);
        return request;
    }
}
