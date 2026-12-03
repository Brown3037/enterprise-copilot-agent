package com.enterprise.copilot.service;

import com.enterprise.copilot.service.KnowledgeBaseService.PolicyHit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PolicyEvidenceCheckTest {
    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', textBlock = """
            提交截止 | 软件订阅降配，最迟要提前几天提交申请？ | 当期权益保留至到期，新规格从下个周期生效。 | 订阅降配申请须至少提前3天提交，新规格从下一订阅周期生效。
            下载有效期 | 订阅发票的下载链接会保留多少天？ | 电子发票申请后7天发送到邮箱，邮件里包含下载链接。 | 电子发票下载链接从发送起有效7天。
            免费返修 | 过保的智能硬件付费维修后，免费返修期限是多久？ | 智能硬件签收后1年内非人为故障可免费换新，过保后可申请付费维修。 | 智能硬件过保付费维修后，免费返修期限为30天。
            分期结算 | 智能硬件分期付款，退货后剩余月供会停止吗？ | 设备在签收后7天内符合条件可退货，赠品与主商品一并寄回。 | 分期订单退货审核通过后，剩余月供停止扣款。
            并行接入 | 企业专线迁址时能同时保留新址和旧址的网络接入吗？ | 客户经理核对新址接入资源后告知迁移方案和预计周期。 | 专线迁移期间，新址和旧址可同时保留网络接入。
            仅有端点 | 专线带宽核验有指定的测速服务器域名和单次测速时长吗？ | 指定的测速服务器为 speed.example.com，请记录测速时间与结果。 | 指定的测速服务器为 speed.example.com。每次测速至少持续30秒。
            仅有时长 | 专线带宽核验有指定的测速服务器域名和单次测速时长吗？ | 每次测速至少持续30秒，使用有线终端直连接入设备。 | 指定的测速服务器为 speed.example.com。每次测速至少持续30秒。
            """)
    void requiresEvidenceForTheSpecificCondition(String scenario, String question, String related, String explicit) {
        var requirements = PolicyEvidenceCheck.requestedConditions(KnowledgeBaseService.normalize(question));
        var relatedHit = new PolicyHit(related, 0.9, Map.of());
        var supportedHit = new PolicyHit(explicit, 0.9, Map.of());
        assertThat(requirements).as(scenario).isNotEmpty();
        assertThat(PolicyEvidenceCheck.supportedEvidence(requirements, List.of(relatedHit))).isEmpty();
        assertThat(PolicyEvidenceCheck.supportedEvidence(requirements, List.of(supportedHit)))
                .containsExactly(supportedHit);
    }
}
