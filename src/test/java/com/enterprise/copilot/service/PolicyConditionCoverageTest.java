package com.enterprise.copilot.service;

import com.enterprise.copilot.service.KnowledgeBaseService.PolicyHit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PolicyConditionCoverageTest {
    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', textBlock = """
            发票重发的两项属性 | 补发电子发票邮件后，原发票号和原开票日期能否保留？ | 电子发票重发时原发票号保持不变。开票日期可在票面查看。 | 电子发票重发时，原发票号和原开票日期均保持不变。
            序列号确认函盖章 | 客服需要归档序列号核实结果和加盖公章的证明。售后能否出具书面证明？ | 售后会出具维修结果的盖章证明。序列号核实需提交两张照片。 | 售后可以出具加盖公章的序列号确认函。
            手工续费后的自动续订状态 | 自动续订已关闭。手工续费会不会把自动续订重新打开？ | 关闭自动续订后下一周期不再自动扣款，但可在到期前手工续费。 | 手工续费后，自动续订状态仍然关闭。
            首次通电故障录像的拼接 | 首次通电故障的视频录了两段，售后允许把录像拼接吗？ | 无法开机的视频需保留，开箱视频可以拼接。 | 故障视频允许拼接，序列号仍应清晰可见。
            退款通知的抄送对象 | 退款处理通知能否抄送项目会计？ | 退款审核通过后原路退回。续费通知会发给项目会计。 | 退款处理通知可以抄送项目会计。
            缺件补发的优先级 | 多笔缺件已经确认，补发规则是按签收时间还是缺件确认时间排序？ | 补发前需按签收时间核对订单。检修按受理时间先后排序。 | 缺件补发须按售后确认时间先后排序。
            排队依据区别于补发时限 | 多笔缺件已经确认，补发规则是按什么时候排序？ | 缺件确认后2天内补发。 | 缺件补发须按售后确认时间先后排序。
            缓冲材料替换及外箱 | 运输损伤取证中原防震内衬可否替换？只保留外箱够不够吗？ | 运输损伤请保留包装，生产维修设备时可以更换防震内衬。 | 运输损伤核验时，损坏的防震内衬可用同规格泡棉替换。运输损伤核验时，必须将外箱和泡棉一并保留。
            多次失联的报障起点 | 一晚反复断线，报障的故障开始时间可以填最早一次吗？ | 报障需填写故障开始时间。服务补偿按最早一次中断核算。 | 多次断网报障时，必须填写最早一次的故障开始时间。
            """)
    void requiresTheRequestedDetailInTheApplicablePolicy(String scenario, String question, String related, String answer) {
        var conditions = PolicyEvidenceCheck.requestedConditions(KnowledgeBaseService.normalize(question));
        var relatedHit = new PolicyHit(related, 0.9, Map.of());
        var supportedHit = new PolicyHit(answer, 0.9, Map.of());

        assertThat(conditions).as(scenario).isNotEmpty();
        assertThat(PolicyEvidenceCheck.supportedEvidence(conditions, List.of(relatedHit))).as(scenario).isEmpty();
        assertThat(PolicyEvidenceCheck.supportedEvidence(conditions, List.of(supportedHit)))
                .as(scenario).containsExactly(supportedHit);
    }
}
