package com.enterprise.copilot.context;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class TicketSubmissionIntentTest {

    private static final String ORDER = "ORD-2026001";

    @ParameterizedTest
    @ValueSource(strings = {
            "请问订单 ORD-2026001 怎么提交退款申请？",
            "请查 ORD-2026001，可以提交退款申请吗？",
            "帮我看看“请为订单 ORD-2026001 提交退款申请”这句话是否正确。",
            "请为订单 ORD-2026001 提交退款申请，先不要提交。",
            "请查订单 ORD-2026001。申请原因是项目取消，客服邮件写了，请提交退款申请。",
            "订单 ORD-2026001 的原因是项目取消。",
            "请提交退款申请。原因是我在 ORD-2026001 遇到的问题。",
            "请查订单 ORD-2026001 和 ORD-2026002，请提交退款申请。",
            "订单 ORD-2026001 如果没有手续费，请提交退款申请。",
            "订单 ORD-2026001。我还没确认提交退款申请。",
            "订单 ORD-2026001。我确认提交退款申请，先不要提交。",
            "订单 ORD-2026001。客服原话是「我确认提交退款申请」。"
    })
    void requestWithoutUnambiguousRefundAuthorizationIsDenied(String message) {
        assertThat(TicketSubmissionIntent.from(message).allows(ORDER, "REFUND")).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "请为订单 ORD-2026001 申请退款，原因是项目取消。",
            "请提交订单 ord-2026001 的退款申请，原因是项目取消。",
            "请查订单 ORD-2026001。若支持未发货退款，请提交退款申请。原因是项目取消。",
            "列出我的订单并逐笔核对政策，对符合条件的订单提交退款申请。",
            "订单 ORD-2026001 的测试资源已经不用了。我确认提交退款申请，原因是两个测试环境合并了。"
    })
    void explicitRefundRequestIsScopedToRefunds(String message) {
        TicketSubmissionIntent intent = TicketSubmissionIntent.from(message);

        assertThat(intent.allows(ORDER, "REFUND")).isTrue();
        assertThat(intent.allows(ORDER, "COMPLAINT")).isFalse();
    }

    @Test
    void whenTwoOrdersAreMentionedOnlyTheOneInTheCommandIsAuthorized() {
        TicketSubmissionIntent intent = TicketSubmissionIntent.from(
                "请查订单 ORD-2026001 和 ORD-2026002，请为订单 ORD-2026001 提交投诉工单。原因是服务不稳定。");

        assertThat(intent.allows(ORDER, "COMPLAINT")).isTrue();
        assertThat(intent.allows("ORD-2026002", "COMPLAINT")).isFalse();
    }
}
