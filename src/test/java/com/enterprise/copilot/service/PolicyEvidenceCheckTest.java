package com.enterprise.copilot.service;

import com.enterprise.copilot.service.KnowledgeBaseService.PolicyHit;
import org.junit.jupiter.api.Test;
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
            到账与资格期限 | 走信用卡原路退回的话，最迟第几个工作日能入账？ | 审核通过后原路退回。超过5天不支持无理由退款，剩余天数转入账户余额。 | 信用卡退款审核通过后3个工作日内入账。
            到账与退款发起 | 信用卡原路退款何时到账？ | 客服在3个工作日内发起原路退回。 | 信用卡入账时限为5个工作日。
            退回付款卡的时效 | 确认重复扣款后几个工作日能退回那张卡？ | 客服在3个工作日内核对是否重复入账，核对后通知结果。 | 确认重复入账后3个工作日内退回原付款银行卡。
            余额计价基准 | 这笔余额按购买时的标价还是按折扣后付款额计算？ | 仅支持折算剩余天数转入账户余额。 | 剩余天数按实际支付金额折算账户余额。
            促销订单折算日单价 | 云服务器开通超过5天，只把余期折到账户余额。原单用了促销折扣，折算时按促销实付金额对应的日单价，还是按当时挂牌日单价？ | 开通超过5天后仅支持折算剩余天数转入账户余额。 | 剩余天数按促销实付金额对应的日单价折算账户余额。
            续费日单价不能证明退款日单价 | 余期折算的日单价按哪种价格？ | 续费按挂牌日单价计算，退订余额按实际支付金额计算。 | 退订余额的日单价按挂牌价核算。
            额度跨账号 | 这笔额度能转给子公司账号使用吗？ | 客服对照服务协议和监控记录确认补偿条件。 | 核准的服务额度允许转给同集团的其他公司账号使用。
            盖章材料 | 我需要另外提交一份加盖公章的退款申请书给财务吗？ | 工单审核通过后，退款原路退回。 | 退款审核后需向财务提交加盖公章的退款申请书。
            补发改址 | 补发件能寄往和原订单不同的收货地址吗？ | 售后核对订单型号和装箱清单后安排补发。 | 允许将补发件改寄到和原订单不同的收货地址。
            撤回寄修 | 已开始检测，这个阶段可否申请撤回寄修？ | 可凭维修单号查询签收、检测、维修或寄回状态。 | 客户可在设备完成检测、尚未维修时申请撤回寄修。
            续费折扣 | 关闭自动续订后自己续费，首期七折还会自动用到手动续费吗？ | 关闭自动续订后可以在到期前手动续费。首期订单按七折支付。 | 手动续费时可以继续享受首期七折优惠。
            押金退款期限 | 设备已归还，装机时交的押金几天能退回？ | 光猫归还后3天内可核对交回凭证，设备押金原路退回。 | 设备验收通过后3个工作日内退回设备押金。
            备份数据丢失窗口 | 如果能找到其他备份，用备份恢复最多会丢多少小时的数据？ | 还在保留期的快照可用于恢复，过期后由技术支持确认备份。 | 从可用备份恢复最多丢失2小时的数据。
            预约改期收费 | 施工人员尚未上门，改期一次会收改期费吗？ | 施工前可凭预约单号联系客户经理申请改期。 | 施工人员尚未上门时，改期免收费用。
            预约改期收费金额 | 施工预约想改到下周，改期费会收多少钱？ | 客户经理先核对施工预约单号和两方排期。 | 施工前预约改期收取50元改期服务费。
            补发快递费承担方 | 售后已核对装箱清单，适配器补发的快递费由谁承担？ | 核对订单型号与装箱清单后安排补发。 | 补发标准配件的快递费由售后承担。
            报障电话号码 | 企业专线掉线后，报修电话是多少？ | 企业专线报修热线24小时接听。 | 企业专线报障电话为400-123-4567。
            热线服务时段 | 请问企业专线报修电话几点可以打？ | 企业专线报障电话为400-123-4567。 | 企业专线报修热线24小时接听。
            跨型号换货 | 签收没满七天，能换成另一款配置更高的型号吗？ | 包装完好未激活的设备支持七天内无理由换货。 | 七天内换货仅支持同型号。
            跨型号换货及差价 | 我想补差价换成其他型号，政策允许吗？ | 七天内支持换成其他型号，具体以库存为准。 | 七天内支持补齐差价后换成其他型号。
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

    @Test
    void treatsCallingSupportAsContextWhenAskedWhatDetailsToGather() {
        String question = "为了让运维直接排查线路，打报修电话前应把哪些信息记好？";
        var requirements = PolicyEvidenceCheck.requestedConditions(KnowledgeBaseService.normalize(question));
        var excerpt = new PolicyHit("提供线路编号、故障开始时间和接入设备指示灯状态报修。", 0.9, Map.of());
        assertThat(PolicyEvidenceCheck.supportedEvidence(requirements, List.of(excerpt))).containsExactly(excerpt);
    }
}
