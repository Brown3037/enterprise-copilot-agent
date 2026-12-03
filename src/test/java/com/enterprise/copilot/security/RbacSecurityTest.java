package com.enterprise.copilot.security;

import com.enterprise.copilot.agent.MultiAgentOrchestratorService;
import com.enterprise.copilot.agent.dto.MultiAgentResponse;
import com.enterprise.copilot.common.GlobalExceptionHandler;
import com.enterprise.copilot.controller.AuthController;
import com.enterprise.copilot.controller.ChatFeedbackController;
import com.enterprise.copilot.controller.ChatController;
import com.enterprise.copilot.controller.HealthController;
import com.enterprise.copilot.controller.InternalBizController;
import com.enterprise.copilot.controller.KnowledgeController;
import com.enterprise.copilot.controller.MetricsController;
import com.enterprise.copilot.controller.NotificationController;
import com.enterprise.copilot.controller.TicketReviewController;
import com.enterprise.copilot.dto.ChatRequest;
import com.enterprise.copilot.mapper.ChatAuditLogMapper;
import com.enterprise.copilot.memory.RedisChatMemory;
import com.enterprise.copilot.notification.TicketNotificationService;
import com.enterprise.copilot.service.AfterSalesTicketService;
import com.enterprise.copilot.service.ChatFeedbackService;
import com.enterprise.copilot.service.CopilotChatService;
import com.enterprise.copilot.service.KnowledgeBaseService;
import com.enterprise.copilot.service.LangGraphBridgeService;
import com.enterprise.copilot.service.TicketReviewService;
import com.enterprise.copilot.tools.CustomerServiceTools;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import reactor.core.publisher.Flux;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(properties = {
        "copilot.security.customer-1001-password=customer-one-test",
        "copilot.security.customer-1002-password=customer-two-test",
        "copilot.security.support-password=support-test",
        "copilot.knowledge.reload-token=knowledge-reload-test",
        "copilot.langgraph.token=workflow-test"
})
@ContextConfiguration(classes = {SpringSecurityConfig.class, AuthController.class, ChatController.class,
        HealthController.class, KnowledgeController.class, MetricsController.class, InternalBizController.class,
        NotificationController.class, TicketReviewController.class, ChatFeedbackController.class,
        LangGraphInternalAuth.class, GlobalExceptionHandler.class, SimpleMeterRegistry.class})
class RbacSecurityTest {

    private static final String RELOAD_TOKEN_HEADER = "X-Knowledge-Reload-Token";
    private static final String CHAT = """
            {"sessionId":"shared-session","message":"Check my order"}
            """;
    private static final String FORGED_CHAT = """
            {"sessionId":"shared-session","message":"Check my order","userId":"U1002"}
            """;
    private static final String INTERNAL_TICKET = """
            {"userId":"U1001","orderNo":"ORD-2026001","ticketType":"REFUND","reason":"Cancelled"}
            """;

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private MeterRegistry meters;
    @MockitoBean
    private CopilotChatService chat;
    @MockitoBean
    private MultiAgentOrchestratorService agents;
    @MockitoBean
    private LangGraphBridgeService langGraph;
    @MockitoBean
    private RedisChatMemory memory;
    @MockitoBean
    private ChatAuditLogMapper audit;
    @MockitoBean
    private KnowledgeBaseService knowledge;
    @MockitoBean
    private CustomerServiceTools customerTools;
    @MockitoBean
    private AfterSalesTicketService tickets;
    @MockitoBean
    private TicketReviewService ticketReviews;
    @MockitoBean
    private TicketNotificationService notifications;
    @MockitoBean
    private ChatFeedbackService feedback;
    @MockitoBean
    private JdbcTemplate jdbc;
    @MockitoBean
    private StringRedisTemplate redis;

    @Test
    void customersCanVoteWithCsrfAndOnlySupportCanAccessBadcases() throws Exception {
        var customer = login("U1001", "customer-one-test", "CUSTOMER");
        var support = login("S1001", "support-test", "SUPPORT");
        UUID turn = UUID.randomUUID();
        String vote = "/api/feedback/" + turn;
        String cases = "/api/feedback/badcases";
        String body = """
                {"helpful":false}
                """;
        mvc.perform(post(vote).session(customer.session()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        mvc.perform(post(vote).session(support.session()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        mvc.perform(post(vote).session(customer.session()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isNoContent());
        verify(feedback).vote(turn, "U1001", false);
        mvc.perform(get(cases).session(customer.session())).andExpect(status().isForbidden());
        mvc.perform(get(cases + "/" + turn).session(customer.session())).andExpect(status().isForbidden());
        mvc.perform(get(cases + "/" + turn + "/regression").session(customer.session()))
                .andExpect(status().isForbidden());
        mvc.perform(post(cases + "/" + turn + "/triage").session(customer.session()).with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(get(cases).session(support.session())).andExpect(status().isOk());
        mvc.perform(post(cases + "/" + turn + "/triage").session(support.session()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"category":"POLICY_EVIDENCE","question":"退款期间公网出流量怎么统计？",
                                 "expectedClauseIds":[],"rationale":"条款只写了流量门槛"}
                                """))
                .andExpect(status().isNoContent());
        verify(feedback).triage(turn, "S1001", ChatFeedbackService.Category.POLICY_EVIDENCE,
                "退款期间公网出流量怎么统计？", List.of(), "条款只写了流量门槛");
    }

    @Test
    void anonymousBrowserMustSignInAndAnonymousApiRequestsAreRejected() throws Exception {
        mvc.perform(get("/"))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrlPattern("**/login"));
        mvc.perform(get("/api/auth/session")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/metrics/summary")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/chat").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(CHAT))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(chat, audit);
    }

    @Test
    void actuatorMetricsRejectAnonymousAndCustomerRequestsAndOtherEndpointsStayClosed() throws Exception {
        var customer = login("U1001", "customer-one-test", "CUSTOMER");
        var support = login("S1001", "support-test", "SUPPORT");

        mvc.perform(get("/actuator/metrics")).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/metrics/http.server.requests").session(customer.session()))
                .andExpect(status().isForbidden());
        mvc.perform(get("/actuator/prometheus").session(customer.session())).andExpect(status().isForbidden());
        mvc.perform(get("/actuator/env").session(support.session())).andExpect(status().isForbidden());
    }

    @Test
    void allChatModesUseTheSignedInCustomerEvenWhenARequestSuppliesAnotherUserId() throws Exception {
        var customer = login("U1001", "customer-one-test", "CUSTOMER");
        when(chat.chatSync(any())).thenReturn("Order reply");
        when(chat.chatStream(any())).thenReturn(Flux.just("Order reply"));
        when(agents.processWithMultiAgent(any()))
                .thenReturn(new MultiAgentResponse(null, null, false, "", 0, "Order reply"));
        when(langGraph.delegateToLangGraph(any())).thenReturn(new LangGraphBridgeService.WorkflowResponse(
                LangGraphBridgeService.Route.INFO_ONLY, List.of("reply"), "Order reply", null));

        submitChat(customer, "/api/chat", FORGED_CHAT).andExpect(status().isOk());
        submitChat(customer, "/api/chat/multi-agent", FORGED_CHAT).andExpect(status().isOk());
        submitChat(customer, "/api/chat/langgraph", FORGED_CHAT).andExpect(status().isOk());
        var stream = submitChat(customer, "/api/chat/stream", FORGED_CHAT)
                .andExpect(request().asyncStarted()).andReturn();
        mvc.perform(asyncDispatch(stream))
                .andExpect(status().isOk()).andExpect(content().string(containsString("Order reply")));

        var requests = ArgumentCaptor.forClass(ChatRequest.class);
        verify(chat).chatSync(requests.capture());
        verify(chat).chatStream(requests.capture());
        verify(agents).processWithMultiAgent(requests.capture());
        verify(langGraph).delegateToLangGraph(requests.capture());
        assertThat(requests.getAllValues()).allSatisfy(payload -> {
            assertThat(payload.getUserId()).isEqualTo("U1001");
            assertThat(payload.getSessionId()).isEqualTo("shared-session");
        });
    }

    @Test
    void clearingMemoryWithTheSameSessionIdAffectsOnlyTheSignedInCustomer() throws Exception {
        var first = login("U1001", "customer-one-test", "CUSTOMER");
        var second = login("U1002", "customer-two-test", "CUSTOMER");
        String sessionPath = "/api/chat/memory/shared-session";

        mvc.perform(first.withCsrf(delete(sessionPath).param("userId", "U1002")))
                .andExpect(status().isNoContent());
        verify(memory).clear(RedisChatMemory.conversationId("U1001", "shared-session"));
        verify(memory, never()).clear(RedisChatMemory.conversationId("U1002", "shared-session"));

        mvc.perform(second.withCsrf(delete(sessionPath))).andExpect(status().isNoContent());
        verify(memory).clear(RedisChatMemory.conversationId("U1002", "shared-session"));
    }

    @Test
    void customerCannotAccessSupportMetricsOrReloadPolicyEvenWithTheReloadToken() throws Exception {
        var customer = login("U1001", "customer-one-test", "CUSTOMER");

        mvc.perform(get("/api/metrics/summary").session(customer.session())).andExpect(status().isForbidden());
        mvc.perform(customer.withCsrf(post("/api/knowledge/reload").header(RELOAD_TOKEN_HEADER, "knowledge-reload-test")))
                .andExpect(status().isForbidden());
        verifyNoInteractions(audit, knowledge);
    }

    @Test
    void supportCanReadMetricsAndMustAlsoSupplyTheConfiguredPolicyReloadToken() throws Exception {
        var support = login("S1001", "support-test", "SUPPORT");
        when(audit.selectMetricsTotals()).thenReturn(new ChatAuditLogMapper.MetricsTotals(1, 1, 42, 0));
        when(knowledge.reloadKnowledgeBase()).thenReturn(new KnowledgeBaseService.ReloadResult("test", 1));

        mvc.perform(get("/api/metrics/summary").session(support.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalRequests").value(1));
        mvc.perform(support.withCsrf(post("/api/knowledge/reload"))).andExpect(status().isForbidden());
        mvc.perform(support.withCsrf(post("/api/knowledge/reload").header(RELOAD_TOKEN_HEADER, "wrong")))
                .andExpect(status().isForbidden());
        verify(knowledge, never()).reloadKnowledgeBase();
        mvc.perform(support.withCsrf(post("/api/knowledge/reload").header(RELOAD_TOKEN_HEADER, "knowledge-reload-test")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.revision").value("test"));
        verify(knowledge).reloadKnowledgeBase();
    }

    @Test
    void signedInBrowserCannotPostWithoutCsrfAndCanChatWithTheSessionToken() throws Exception {
        var support = login("S1001", "support-test", "SUPPORT");

        mvc.perform(post("/api/chat").session(support.session()).contentType(MediaType.APPLICATION_JSON).content(CHAT))
                .andExpect(status().isForbidden());
        verifyNoInteractions(chat);
        when(chat.chatSync(any())).thenReturn("Policy reply");
        submitChat(support, "/api/chat", CHAT)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").value("Policy reply"));
        var loggedRequest = ArgumentCaptor.forClass(ChatRequest.class);
        verify(chat).chatSync(loggedRequest.capture());
        assertThat(loggedRequest.getValue().getUserId()).isEqualTo("S1001");
    }

    @Test
    void onlySupportCanReviewTicketsAndReviewerComesFromTheLoginSession() throws Exception {
        var customer = login("U1001", "customer-one-test", "CUSTOMER");
        var support = login("S1001", "support-test", "SUPPORT");
        String reviewPath = "/api/tickets/TKT-20261129-1234/review";
        String review = """
                {"decision":"REJECTED","reason":"Policy does not apply","reviewerId":"U1002"}
                """;

        mvc.perform(get("/api/tickets/pending").session(customer.session())).andExpect(status().isForbidden());
        mvc.perform(customer.withCsrf(post(reviewPath)).contentType(MediaType.APPLICATION_JSON).content(review))
                .andExpect(status().isForbidden());
        mvc.perform(post(reviewPath).session(support.session()).contentType(MediaType.APPLICATION_JSON).content(review))
                .andExpect(status().isForbidden());
        verifyNoInteractions(ticketReviews);

        when(ticketReviews.listPending(10)).thenReturn(List.of());
        when(ticketReviews.review("TKT-20261129-1234", "S1001", TicketReviewService.Decision.REJECTED,
                "Policy does not apply"))
                .thenReturn(new TicketReviewService.ReviewReceipt("TKT-20261129-1234", "REJECTED", "S1001",
                        "Policy does not apply", LocalDateTime.of(2026, 11, 29, 12, 0)));
        mvc.perform(get("/api/tickets/pending").session(support.session()).param("limit", "10"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/tickets/pending").session(support.session()).param("limit", "101"))
                .andExpect(status().isBadRequest());
        mvc.perform(support.withCsrf(post(reviewPath)).contentType(MediaType.APPLICATION_JSON).content(review))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REJECTED"))
                .andExpect(jsonPath("$.data.reviewerId").value("S1001"));
        verify(ticketReviews).review("TKT-20261129-1234", "S1001", TicketReviewService.Decision.REJECTED,
                "Policy does not apply");
    }

    @Test
    void inboxUsesTheCurrentCustomerAndCannotBeReadWithSupportCredentials() throws Exception {
        var customer = login("U1001", "customer-one-test", "CUSTOMER");
        var support = login("S1001", "support-test", "SUPPORT");
        when(notifications.listForUser("U1001", 20)).thenReturn(List.of());

        mvc.perform(get("/api/notifications").session(support.session()).param("userId", "U1001"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(notifications);
        mvc.perform(get("/api/notifications").session(customer.session()).param("userId", "U1002"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").isArray());
        verify(notifications).listForUser("U1001", 20);
    }

    @Test
    void internalCallbacksRequireServiceCredentialsAndDoNotRequireBrowserCsrf() throws Exception {
        var support = login("S1001", "support-test", "SUPPORT");
        mvc.perform(get("/api/internal/orders").session(support.session()).param("userId", "U1001"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/internal/tickets").session(support.session())
                        .contentType(MediaType.APPLICATION_JSON).content(INTERNAL_TICKET))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(customerTools, tickets);

        when(customerTools.listOwnedOrders("U1001")).thenReturn(List.of());
        when(tickets.createWorkflowTicket("U1001", "ORD-2026001", "REFUND", "Cancelled"))
                .thenReturn(new AfterSalesTicketService.TicketResult(
                        AfterSalesTicketService.TicketStatus.CREATED, "TKT-TEST", "Created"));
        mvc.perform(get("/api/internal/orders").param("userId", "U1001")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer workflow-test"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/internal/tickets").header(HttpHeaders.AUTHORIZATION, "Bearer workflow-test")
                        .contentType(MediaType.APPLICATION_JSON).content(INTERNAL_TICKET))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.ticketNo").value("TKT-TEST"));
        verify(customerTools).listOwnedOrders("U1001");
        verify(tickets).createWorkflowTicket("U1001", "ORD-2026001", "REFUND", "Cancelled");
    }

    @Test
    void internalTicketCallbackForwardsTheIdempotencyKeyAfterAuthenticating() throws Exception {
        String idempotencyKey = "Refund:Workflow-01";
        mvc.perform(post("/api/internal/tickets").header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON).content(INTERNAL_TICKET))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(tickets);

        when(tickets.createWorkflowTicket("U1001", "ORD-2026001", "REFUND", "Cancelled", idempotencyKey))
                .thenReturn(new AfterSalesTicketService.TicketResult(
                        AfterSalesTicketService.TicketStatus.CREATED, "TKT-TEST", "Created"));
        mvc.perform(post("/api/internal/tickets").header(HttpHeaders.AUTHORIZATION, "Bearer workflow-test")
                        .header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON).content(INTERNAL_TICKET))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.ticketNo").value("TKT-TEST"));
        verify(tickets).createWorkflowTicket("U1001", "ORD-2026001", "REFUND", "Cancelled", idempotencyKey);
    }

    @Test
    void publicHealthOnlyReturnsDependencyStatus() throws Exception {
        when(jdbc.queryForObject("SELECT 1", Integer.class)).thenReturn(1);
        when(redis.execute(ArgumentMatchers.<RedisCallback<String>>any())).thenReturn("PONG");

        mvc.perform(get("/api/health/check")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.service").value("UP"))
                .andExpect(jsonPath("$.data.mysqlStatus").value("OK"))
                .andExpect(jsonPath("$.data.redisStatus").value("OK"))
                .andExpect(jsonPath("$.data.sampleOrders").doesNotExist())
                .andExpect(jsonPath("$.data.mysqlOrderCount").doesNotExist());
    }

    @Test
    void ticketMetricRecordsBusinessRejectionsEvenWhenTheHttpRequestSucceeds() throws Exception {
        var rejected = meters.timer("copilot.ticket.create", "outcome", "rejected");
        long before = rejected.count();
        when(tickets.createWorkflowTicket("U1001", "ORD-2026001", "REFUND", "Cancelled"))
                .thenReturn(new AfterSalesTicketService.TicketResult(
                        AfterSalesTicketService.TicketStatus.REJECTED, null, "Rejected by policy"));

        mvc.perform(post("/api/internal/tickets").header(HttpHeaders.AUTHORIZATION, "Bearer workflow-test")
                        .contentType(MediaType.APPLICATION_JSON).content(INTERNAL_TICKET))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("REJECTED"));
        assertThat(rejected.count()).isEqualTo(before + 1);
    }

    @Test
    void logoutInvalidatesTheAuthenticatedSession() throws Exception {
        var customer = login("U1001", "customer-one-test", "CUSTOMER");

        mvc.perform(customer.withCsrf(post("/logout"))).andExpect(status().is3xxRedirection());
        assertThat(customer.session().isInvalid()).isTrue();
        mvc.perform(get("/api/auth/session")).andExpect(status().isUnauthorized());
    }

    private BrowserSession login(String username, String password, String role) throws Exception {
        var csrfResponse = mvc.perform(get("/api/auth/csrf"))
                .andExpect(status().isOk()).andReturn();
        var loginCsrf = json.readTree(csrfResponse.getResponse().getContentAsByteArray()).path("data");
        var anonymousSession = (MockHttpSession) csrfResponse.getRequest().getSession(false);
        assertThat(anonymousSession).isNotNull();

        var loginResult = mvc.perform(post("/login").session(anonymousSession)
                        .param("username", username).param("password", password)
                        .param(loginCsrf.path("parameterName").asText(), loginCsrf.path("token").asText()))
                .andExpect(status().is3xxRedirection()).andReturn();
        var authenticatedSession = (MockHttpSession) loginResult.getRequest().getSession(false);
        assertThat(authenticatedSession).isNotNull();

        var sessionResponse = mvc.perform(get("/api/auth/session").session(authenticatedSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.userId").value(username))
                .andExpect(jsonPath("$.data.role").value(role))
                .andReturn();
        var authenticated = json.readTree(sessionResponse.getResponse().getContentAsByteArray()).path("data");
        String csrfHeader = authenticated.path("csrfHeader").asText();
        String csrfToken = authenticated.path("csrfToken").asText();
        assertThat(csrfHeader).isNotBlank();
        assertThat(csrfToken).isNotBlank();
        return new BrowserSession(authenticatedSession, csrfHeader, csrfToken);
    }

    private ResultActions submitChat(BrowserSession session, String path, String payload) throws Exception {
        return mvc.perform(session.withCsrf(post(path)).contentType(MediaType.APPLICATION_JSON).content(payload));
    }

    private record BrowserSession(MockHttpSession session, String csrfHeader, String csrfToken) {
        MockHttpServletRequestBuilder withCsrf(MockHttpServletRequestBuilder request) {
            return request.session(session).header(csrfHeader, csrfToken);
        }
    }
}
