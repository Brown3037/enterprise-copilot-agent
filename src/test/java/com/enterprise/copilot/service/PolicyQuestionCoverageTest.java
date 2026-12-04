package com.enterprise.copilot.service;

import com.enterprise.copilot.service.KnowledgeBaseService.PolicyHit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PolicyQuestionCoverageTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            可以委托同事提交验收记录吗 | 可委托同事填写维修单。验收记录需要存档。 | 验收记录可以由授权代表代为提交。
            能否合并两条线路的验收凭证 | 两条线路可以共用接入设备。验收凭证需要留档。 | 两条线路必须分别保留验收凭证。
            系统是否会自动更新退款收款账户 | 可以由客服人工更新退款收款账户。 | 退款收款账户只能人工更新。
            报修登记后可以省略值班记录吗 | 可省略工位说明。值班记录用于核对断网现象。 | 报修时仍须提供值班记录。
            改期后是否能沿用当前项目验证码 | 当前项目验证码发送到手机。改期后可以沿用联系人信息。 | 改期后可以沿用当前项目验证码。
            """)
    void requiresAnExplicitDecisionOnTheSameObject(String question, String related, String supported) {
        var conditions = PolicyQuestionCoverage.requested(KnowledgeBaseService.normalize(question));
        assertThat(conditions).isNotEmpty();
        assertThat(PolicyEvidenceCheck.supportedEvidence(List.of(conditions), List.of(hit(related)))).isEmpty();
        assertThat(PolicyEvidenceCheck.supportedEvidence(List.of(conditions), List.of(hit(supported))))
                .containsExactly(hit(supported));
    }

    @Test
    void keepsTheStatedBackgroundSeparateFromTheInquiry() {
        assertThat(PolicyQuestionCoverage.requested("我已经撤回旧申请，重新申请需要准备哪些资料")).isEmpty();
    }

    @Test
    void doesNotTreatPendingConfirmationAsTheRequestedPolicy() {
        var requirements = PolicyEvidenceCheck.requestedConditions("能否合并两条线路的验收凭证");
        assertThat(requirements).isNotEmpty();
        assertThat(PolicyEvidenceCheck.supportedEvidence(requirements,
                List.of(hit("售后需要核对是否允许合并两条线路的验收凭证。")))).isEmpty();
    }

    private static PolicyHit hit(String content) {
        return new PolicyHit(content, 0.9, Map.of());
    }
}
