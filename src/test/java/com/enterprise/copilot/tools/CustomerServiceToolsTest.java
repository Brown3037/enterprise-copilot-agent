package com.enterprise.copilot.tools;

import com.enterprise.copilot.context.ToolTraceContext;
import com.enterprise.copilot.mapper.BizOrderMapper;
import com.enterprise.copilot.mapper.ServiceTicketMapper;
import com.enterprise.copilot.service.AfterSalesTicketService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.ai.chat.model.ToolContext;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class CustomerServiceToolsTest {

    private static final String ORDER = "ORD-2026001";
    private static final String EXPLICIT_REQUEST = "请为订单 ORD-2026001 提交退款申请，原因是项目取消。";

    private final AfterSalesTicketService tickets = mock(AfterSalesTicketService.class);
    private final CustomerServiceTools tools = new CustomerServiceTools(
            mock(BizOrderMapper.class), mock(ServiceTicketMapper.class), tickets);

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "P03,U1001,请查订单 ORD-2026001 未发货云服务器的退款政策，我只想核对条件，不要提交。原因是项目取消，但我今天只咨询。,项目取消",
            "P04,U1002,请查我的订单 ORD-2026001 是否符合云服务器尚未开通的退款政策，先只查询，不要提交工单。原因是预算调整，我之后再决定。,预算调整"
    })
    void consultationCannotCreateTicket(String caseId, String userId, String message, String reason) {
        String reply = tools.createAfterSalesTicket(ORDER, "REFUND", reason, context(userId, message));

        assertThat(reply).contains("创建工单失败");
        verifyNoInteractions(tickets);
    }

    @Test
    void explicitRequestAllowsMatchingTicket() {
        when(tickets.createTicket("U1001", ORDER, "REFUND", "项目取消")).thenReturn("已登记待审核");

        String reply = tools.createAfterSalesTicket(ORDER, " refund ", "项目取消", context("U1001", EXPLICIT_REQUEST));

        assertThat(reply).isEqualTo("已登记待审核");
        verify(tickets).createTicket("U1001", ORDER, "REFUND", "项目取消");
    }

    @Test
    void humanHandoffBlocksTicketSubmissionEvenIfTheModelCallsTheTool() {
        String message = "请为订单 ORD-2026001 提交退款申请。然后直接转人工。原因是项目取消。";

        String reply = tools.createAfterSalesTicket(ORDER, "REFUND", "项目取消", context("U1001", message));

        assertThat(reply).contains("创建工单失败");
        verifyNoInteractions(tickets);
    }

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource({"ORD-2026002,REFUND", "ORD-2026001,COMPLAINT"})
    void explicitRequestCannotAuthorizeOtherOrdersOrTypes(String orderNo, String ticketType) {
        String reply = tools.createAfterSalesTicket(orderNo, ticketType, "项目取消", context("U1001", EXPLICIT_REQUEST));

        assertThat(reply).contains("创建工单失败");
        verifyNoInteractions(tickets);
    }

    @Test
    void modelArgumentsCannotReplaceCurrentTurnAuthorization() {
        ToolTraceContext previousTurn = new ToolTraceContext("U1001", EXPLICIT_REQUEST);
        previousTurn.finishAndGetTools();

        String reply = tools.createAfterSalesTicket(ORDER, "REFUND", EXPLICIT_REQUEST,
                context("U1001", "请查一下订单 ORD-2026001 的退款政策。"));
        String staleReply = tools.createAfterSalesTicket(ORDER, "REFUND", "项目取消",
                new ToolContext(Map.of(ToolTraceContext.CONTEXT_KEY, previousTurn)));

        assertThat(reply).contains("创建工单失败");
        assertThat(staleReply).contains("无法处理");
        verifyNoInteractions(tickets);
    }

    private static ToolContext context(String userId, String message) {
        return new ToolContext(Map.of(ToolTraceContext.CONTEXT_KEY, new ToolTraceContext(userId, message)));
    }
}
