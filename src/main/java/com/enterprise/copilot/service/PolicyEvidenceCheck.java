package com.enterprise.copilot.service;

import com.enterprise.copilot.service.KnowledgeBaseService.PolicyHit;

import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/** Checks whether the retrieved text supports a specific detail requested by the customer. */
final class PolicyEvidenceCheck {

    private static final Pattern QUESTION_PARTS = Pattern.compile("[。!?；;\\r\\n]+");
    private static final String NUMBER = "(?:\\d{1,8}(?:\\.\\d{1,4})?|[零一二两三四五六七八九十百半]{1,12})";
    private static final String DURATION = NUMBER + "\\s*(?:个)?(?:工作日|自然日|小时|分钟|天|日|周|月|年)";
    private static final String TIME_QUESTION = "多久|多长时间|等多长|几(?:个)?(?:工作日|自然日|小时|天|周|月)"
            + "|多少(?:个)?(?:工作日|小时|天|日)|何时|什么时候|哪天|几时|最晚|最迟|"
            + "(?:时限|时效|期限|周期)(?:要求|限制)?(?:为|是|有)?(?:多少|多长|什么|多久|$)|"
            + DURATION + "(?:之内|以内|内|\\s*(?:还是|或))";
    private static final String AMOUNT = "\\d{1,8}(?:\\.\\d{1,4})?\\s*(?:元|%|折)";
    private static final String AMOUNT_QUESTION = "多少钱|多少(?:元|钱|费用)|具体(?:金额|价格|额度)|(?:价格|金额|额度)是?多少|"
            + "收费标准|计费标准|价目|补偿标准|赔付标准|收费多少|收多少|扣多少|赔多少|退多少|补多少|"
            + "怎么算|如何计算|按.{0,14}(?:来?算|计算|折算|收费|计费)";
    private static final String DETAIL_QUESTION = "是否|能否|能不能|可不可以|可以|有无|有没有|会不会|要不要|"
            + "什么|哪些|多少|还是|怎么|如何|哪(?:个|种)|几个|支持|谁负责|谁承担|由谁";
    private static final String NAMED_DETAIL_GAP = "[^。;?!，,\\r\\n]{0,22}";
    private static final String PHONE_CONTACT = "电话|热线|联系号码";
    private static final String PHONE_NUMBER_QUESTION = "(?:" + PHONE_CONTACT + ")(?:的)?(?:号码)?\\s*"
            + "(?:(?:是|为)?(?:多少|什么|哪个|哪些)|(?:怎么|如何)(?:查|找|获取|拨打|联系))"
            + "|(?:哪个|哪一个|什么)(?:报修|报障|客服|服务)?(?:" + PHONE_CONTACT + ")"
            + "|(?:拨打|拨|打)(?:哪个|哪一个|什么)号码";
    private static final String PHONE_HOURS_QUESTION = near(PHONE_CONTACT, "工作时间|服务时段|24\\s*小时|(?:几点|何时|什么时候)"
            + "(?:能|可|可以|开始)?(?:接听|打|有人|上班|下班)|(?:有|无)人接听", NAMED_DETAIL_GAP);
    private static final String CLOCK_TIME = "\\d{1,2}(?::[0-5]\\d|点(?:[0-5]?\\d分)?)";
    private static final String EXCHANGE = "换货|调换|换购|换成|换为|换作|更换|换一(?:台|款|种)|换(?:高配|低配)";
    private static final String OTHER_MODEL = "跨(?:型号|款式|规格|配置)|(?:另(?:一[个种款档台]?|个)?|其他|其它|别的|不同|任意)"
            + "[^。;?!，,\\r\\n]{0,6}(?:型号|款式|规格|配置)|(?:更高|更低)(?:的)?(?:规格|配置)|高配版|低配版";
    private static final String EXCHANGE_MODEL_POLICY = near("支持|允许|可以|不可|不得|不能|不予|禁止",
            OTHER_MODEL, NAMED_DETAIL_GAP) + "|(?:仅能|仅限|仅支持|只可|只能|只限|只支持|必须)"
            + "[^。;?!，,\\r\\n]{0,12}(?:同|相同|原)(?:型号|规格|配置|款)";
    private static final String PRICE_DIFFERENCE = "差价|价差";
    private static final String PRICE_DIFFERENCE_POLICY = "(?:补(?:足|齐|缴)?|支付|收取|退(?:回|还)?|免除|免收)"
            + "[^。;?!，,\\r\\n]{0,6}(?:" + PRICE_DIFFERENCE + ")|(?:" + PRICE_DIFFERENCE + ")"
            + "[^。;?!，,\\r\\n]{0,6}(?:退回|退还|补足|补齐|支付|收取|结算|核算)";
    private static final String REFUND_POSTING = "到账|入账(?!户)|收到退款";
    private static final String REFUND_PAYOUT = "打款|款项退回|原路退回|退回原.{0,12}账户|"
            + "(?:退回(?:到|至)?|退还至?|退到|退至)(?:原|那张|同一张)?(?:付款|支付)?(?:信用卡|银行卡|卡)";
    private static final String PAYOUT_TIME_QUESTION =
            "(?:" + REFUND_PAYOUT + ")(?:最晚|最迟|需要|要)?\\s*(?:" + TIME_QUESTION + ")"
                    + "|(?:" + TIME_QUESTION + ")[^。;?!，,]{0,10}(?:" + REFUND_PAYOUT + ")";
    private static final String PRICE_BASIS = "标价|挂牌价|原价|折后价|付款额|(?:实付|实际支付|实际付款)(?:的)?(?:金额|款额|价格)";
    private static final String PRICE_CALCULATION = "(?:计算|折算|折成|核算|为准|作为基数)";
    private static final String PRICE_BASIS_FORMULA = "(?:按|以)[^。;?!，,]{0,12}(?:" + PRICE_BASIS
            + ")[^。;?!，,]{0,8}" + PRICE_CALCULATION;
    private static final String DAILY_RATE = "日单价|日均单价|日均价|(?:每日|每天)(?:的)?(?:单价|价格)";
    private static final String DAILY_RATE_FORMULA = "(?:" + DAILY_RATE + ")[^。;?!，,]{0,8}(?:"
            + PRICE_BASIS_FORMULA + ")|(?:按|以)[^。;?!，,]{0,12}(?:(?:挂牌|促销|原|折后)|(?:"
            + PRICE_BASIS + ")[^。;?!，,]{0,8})(?:" + DAILY_RATE + ")[^。;?!，,]{0,8}" + PRICE_CALCULATION;
    private static final String TRAFFIC_ACCOUNTING_QUESTION = "计入|算入|纳入|算不算|只算|也算|都算|"
            + "(?:统计|计量|计算)口径|(?:怎么|如何)(?:计|算|统计)";
    private static final String TRAFFIC_ACCOUNTING_EVIDENCE = "计入|算入|纳入|计作|(?:只|仅)(?:统计|计|算)|"
            + "不(?:统计|算)";
    private static final String APPLICATION_SUBMISSION =
            "(?:提交|递交|发起|受理)(?:降配|变更)?申请|(?:降配|变更)申请|申请(?:截止|时限|期限)";
    private static final String APPLICATION_CUTOFF = "提前\\s*" + DURATION
            + "|(?:到期|周期开始|账期开始)前\\s*" + DURATION
            + "|(?:截止到|截止至|截至)\\s*(?:每月|\\d{1,2}月)\\s*\\d{1,2}[日号]";
    private static final String INVOICE_DOWNLOAD_LINK =
            "(?:下载|取票)链接|(?:发票|票据)(?:链接|下载地址)|下载地址";
    private static final String POST_REPAIR_COVERAGE =
            "免费返修|返修(?:期|期限|保障|质保)|(?:维修|换件)后.{0,6}(?:保障|保修|质保)|(?:维修|换件)(?:保修|质保)(?:期|期限)";
    private static final String INSTALLMENT_PAYMENT = "月供|分期(?:付款|账单|合同|还款)?|剩余期款";
    private static final String INSTALLMENT_ACTION = "停扣|停止(?:扣款|扣费|还款)?|继续(?:扣款|扣费|还款)|"
            + "终止|解除|取消|结清|另行处理|照常还款";
    private static final String NEW_AND_OLD_SITE = "新旧(?:址|地址|两地|办公室)|两个地址|两地|"
            + "(?:新址|新地址).{0,8}(?:旧址|旧地址|原址)|(?:旧址|旧地址|原址).{0,8}(?:新址|新地址)";
    private static final String PARALLEL_NETWORK_ACCESS =
            "(?:同时|并行)[^。;?!，,]{0,12}(?:接入|联网|通网|在线|开通专线|使用专线)|双线并行";
    // The site names can occur inside the access phrase, for example “同时保留新址和旧址的网络接入”.
    private static final String PARALLEL_SITE_ACCESS = inSameSentence(NEW_AND_OLD_SITE, PARALLEL_NETWORK_ACCESS);
    private static final String SPEED_TEST_ENDPOINT = "(?:测速|测试)(?:使用的|用的)?(?:服务器|节点|端点|站点)|"
            + "(?:测速|测试)[^。;?!，,]{0,8}(?:域名|IP\\s*地址|URL)";
    private static final String NETWORK_ADDRESS =
            "\\b(?:[A-Z0-9-]+\\.)+[A-Z]{2,63}\\b|\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b";
    private static final String SPEED_TEST_RUN = "(?:每次|单次)(?:带宽)?(?:测速|测试)|测速(?:的)?(?:时长|持续时间|耗时)";
    private static final String SPEED_TEST_DURATION = NUMBER + "\\s*(?:秒(?:钟)?|分钟|小时)";
    private static final String RENEWAL = "续费|续订|续约";
    private static final String RENEWAL_OFFER = "优惠|折扣|促销价|折后价|" + NUMBER + "\\s*折";
    private static final String OFFER_REUSE = "沿用|延续|续用|复用|套用|继续(?:使用|享受|生效|适用)|"
            + "自动(?:用到|应用|使用|享受|抵扣)|还(?:能|会|可)(?:用|享受)";
    private static final String OFFER_REUSE_DECISION = "(?:可|可以|允许|仍可|将|会|不再|不可|不得|不会|不予)"
            + "(?:继续)?(?:沿用|延续|使用|享受|适用|生效|抵扣)|不(?:适用|延续|沿用|提供)|仅限(?:首年|首期|首次)";
    private static final String DEPOSIT = "押金|保证金";
    private static final String RETURN_MONEY = "(?:原路)?(?:退还|退回|返还)";
    private static final String DEPOSIT_REFUND = RETURN_MONEY + "(?:设备)?(?:" + DEPOSIT + ")"
            + "|(?:" + DEPOSIT + ")(?:的)?(?:退款|退还|退回|返还)";
    private static final String PENDING_DEVICE_RETURN = "(?<!已)(?<!已经)(?<!刚)(?<!刚刚)(?<!已完成)"
            + "(?:归还|交回)(?!(?:设备|光猫|路由器)?(?:了|完|过)|凭证)";
    private static final String RECOVERY_POINT = "恢复点(?:目标)?|\\bRPO\\b";
    private static final String DATA_LOSS = "(?:丢失|损失|丢)";
    private static final String DATA_LOSS_TIME_QUESTION = TIME_QUESTION + "|(?:几|多少)(?:秒|分钟)|多少时间";
    private static final String RESCHEDULING = "改期|改约|变更预约";
    private static final String RESCHEDULING_FEE = "(?:" + RESCHEDULING + ")(?:服务|手续)?费(?:用)?";
    private static final List<Condition> CONDITIONS = List.of(
            fact(inSameSentence(RENEWAL, near(RENEWAL_OFFER, OFFER_REUSE)),
                    inSameSentence(RENEWAL, near(RENEWAL_OFFER, OFFER_REUSE_DECISION
                            + "|(?:按|以)(?:续费时价格|当期价|原价)"))),
            fact(inSameSentence(DEPOSIT, near(RETURN_MONEY + "|退款", TIME_QUESTION)),
                    durationOfRefundEvent(DEPOSIT_REFUND)
                            + "|(?:" + DEPOSIT + ")[^。;?!，,\\r\\n]{0,14}(?:" + durationOfRefundEvent(RETURN_MONEY) + ")"
                            + "|(?:" + DEPOSIT + ")(?:不予|不可|不会|不)(?:退还|退回|返还)"),
            fact(DATA_LOSS + "[^。;?!，,\\r\\n]{0,5}(?:" + DATA_LOSS_TIME_QUESTION + ")[^。;?!，,\\r\\n]{0,7}数据"
                            + "|" + near("数据" + DATA_LOSS + "|" + RECOVERY_POINT,
                            DATA_LOSS_TIME_QUESTION + "|上限|多少|多长|是什么"),
                    "(?:" + RECOVERY_POINT + ")\\s*\\)?\\s*(?:上限为?|不超过|最多|为|是|[:=≤])?\\s*" + DURATION
                            + "|(?:最多|至多|不超过)\\s*(?:会|可能)?\\s*" + DATA_LOSS + "\\s*" + DURATION + "\\s*的?数据"
                            + "|数据" + DATA_LOSS + "(?:时长|上限)(?:为|不超过)?\\s*" + DURATION
                            + "|(?:零|无)数据丢失|不会" + DATA_LOSS + "(?:任何)?数据"),
            fact(near(RESCHEDULING_FEE, DETAIL_QUESTION + "|会收|收不收|要收|免收")
                            + "|(?:" + RESCHEDULING + ")[^。;?!，,\\r\\n]{0,12}"
                            + "(?:(?:是否|会不会|会|需要|要不要)(?:额外)?(?:收费|收钱|收取费用|付费)|(?:收费|收钱|免费|付费)(?:吗|么))",
                    "(?:" + RESCHEDULING_FEE + ")\\s*(?:为|是|[:=])?\\s*" + AMOUNT
                            + "|(?:" + RESCHEDULING + ")[^。;?!，,\\r\\n]{0,12}"
                            + "(?:不收费|免费|(?:不收取|免收)(?:费用|手续费|服务费)|收取\\s*" + AMOUNT + ")"
                            + "|(?:免收|不收取|不收)\\s*(?:" + RESCHEDULING_FEE + ")"),
            fact(near(APPLICATION_SUBMISSION, "最晚|最迟|提前|截止|截至"),
                    near(APPLICATION_SUBMISSION, APPLICATION_CUTOFF)),
            fact(near(INVOICE_DOWNLOAD_LINK, "有效期|保留(?:期|时长)|(?:有效|保留|过期|失效).{0,6}(?:" + TIME_QUESTION
                            + ")|(?:会不会|是否|多久|何时|什么时候)(?:过期|失效)"),
                    near(INVOICE_DOWNLOAD_LINK, "(?:保留|有效(?:期为)?)[^。;，,]{0,4}" + DURATION
                            + "|" + DURATION + "[^。;，,]{0,12}(?:有效|过期|失效)|永久有效|长期有效|不过期")),
            fact(near(POST_REPAIR_COVERAGE, TIME_QUESTION + "|期限|有效期"),
                    near(POST_REPAIR_COVERAGE, DURATION) + "|(?:不提供|不支持|没有)免费返修"),
            fact(near(INSTALLMENT_PAYMENT, INSTALLMENT_ACTION),
                    near(INSTALLMENT_PAYMENT, INSTALLMENT_ACTION)),
            fact(PARALLEL_SITE_ACCESS, PARALLEL_SITE_ACCESS),
            fact(near(SPEED_TEST_ENDPOINT, "指定|推荐|哪个|哪些|什么|哪里|哪台|是否|有没有|有无|多少"),
                    near(SPEED_TEST_ENDPOINT, NETWORK_ADDRESS + "|不指定|无固定|任意|任选")),
            fact(near(SPEED_TEST_RUN, "持续|时长|至少|" + TIME_QUESTION),
                    near(SPEED_TEST_RUN, "(?:持续|至少|时长(?:为)?|不得少于)\\s*" + SPEED_TEST_DURATION
                            + "|无(?:最短|固定)?时长要求")),
            fact("税率|税点|税额", "(?:税率|税点|税额)[^。;]{0,16}" + AMOUNT + "|免税|零税率"),
            fact("(?:发票|开票).{0,14}(?:金额|实付|实收)|(?:金额|实付).{0,12}(?:发票|开票)",
                    "(?:发票|开票)[^。;]{0,22}(?:已支付金额|实付金额)|(?:已支付金额|实付金额)[^。;]{0,18}(?:发票|开票)"),
            namedDetail("纸质发票|纸票|红冲|冲红|红字发票|发票.{0,8}(?:换开|重开|重寄)|(?:换开|重开|重寄).{0,8}发票"),
            namedDetail("备用机|备机|代用机|替用设备"),
            namedDetail("\\b(?:KMS|BGP|ASN)\\b|密钥规格|密钥长度|加密算法|波特率|校验位|串口参数"),
            namedDetail("来回运费|往返运费|回寄运费|寄回运费|运费|邮费|快递费|配送费|包邮|运保费"),
            namedDetail("检测费|检测费用|检测收费|检修费"),
            namedDetail("上门取件|上门取货|取件服务|上门回收"),
            namedDetail("自动备份|定期备份|快照加密|跨区域快照|保留份数|快照容量"),
            namedDetail("测速达标率|达标比率|达标比例|达标百分比|最低达标|最低保障速率"),
            namedDetail("免违约金|违约金|押金|保证金|滞纳金"),
            namedDetail("线上入口|自助入口|在线入口|提交入口|工单入口"),
            namedDetail("公章|盖章|申请书|签字|营业执照|身份证|合同原件"),
            namedDetail("更换收货地址|变更收货地址|不同的收货地址|改寄|改配送地址"),
            namedDetail("撤回|撤销|中途取回|提前取回|中止维修|取消寄修"),
            namedDetail("转给|转让|转赠|共享额度|跨账号"),
            namedDetail("补发整机|整机补发|新标签|重新贴标|补寄标签|更换标签"),
            namedDetail("收件仓库|寄回地址|收件地址|寄修地址|收货地址|仓库地址"),
            fact(PHONE_NUMBER_QUESTION, near(PHONE_CONTACT, "\\d{3,4}(?:[ -]?\\d){4,11}", NAMED_DETAIL_GAP)),
            fact(PHONE_HOURS_QUESTION, near(PHONE_CONTACT, "全天|24\\s*小时|" + CLOCK_TIME
                    + "\\s*(?:至|到|[-~—])\\s*" + CLOCK_TIME + "|(?:仅|只在)(?:工作日|工作时间)(?:接听|有人)",
                    NAMED_DETAIL_GAP)),
            fact(near(EXCHANGE, OTHER_MODEL, NAMED_DETAIL_GAP),
                    inSamePart(EXCHANGE, EXCHANGE_MODEL_POLICY, "。;?!，,\\r\\n")),
            fact(near(EXCHANGE, PRICE_DIFFERENCE, NAMED_DETAIL_GAP),
                    inSamePart(EXCHANGE, PRICE_DIFFERENCE_POLICY, "。;?!，,\\r\\n")),
            fact("(?:最多|最少|上限|下限).{0,12}(?:几|多少)次|(?:改期|申请|重试|更换|补发).{0,9}(?:几|多少)次",
                    "(?:最多|最少|上限|下限|限).{0,8}" + NUMBER + "\\s*次|不限次数|无次数限制"),
            fact(near("保修|质保|保留期|有效期", "重新(?:起算|计算|开始|算)|沿用.{0,8}(?:到期日|期限)|从.{0,12}(?:起算|重新算)"),
                    near("保修|质保|保留期|有效期", "重新(?:起算|计算|开始|算)|沿用.{0,8}(?:到期日|期限)|不重新计算")),
            fact(near("折算|计费|收费|价格|赔偿|赔付|折扣|折旧", AMOUNT_QUESTION + "|按天|按月|整月"),
                    near("折算|计费|收费|价格|赔偿|赔付|折扣|折旧", AMOUNT + "|按日|按天|按月|按实际支付|按原价|免收")),
            fact(near("恢复流量费|恢复费用|费率|每\\s*GB", AMOUNT_QUESTION + "|收费|每\\s*GB"),
                    near("恢复流量|恢复费用|费率|GB", AMOUNT + "|免收|免费")),
            trafficAccounting("内网(?:传输|流量)?"),
            trafficAccounting("公网(?:出流量|入流量|流量|传输)?"),
            fact(near("重复(?:扣款|入账)|退款|退费|款项", "原路退回.{0,16}(?:还是|或者)|转为(?:服务|账户)余额|"
                            + "退还渠道|(?:退到|退回到)(?:哪|什么)"),
                    "原路退回|折算[^。;]{0,16}账户余额|退回至原(?:付款|支付)账户"),
            fact(near(REFUND_POSTING, TIME_QUESTION) + "|(?:退款|退费)(?:要|需要)?多久\\s*$",
                    durationOfRefundEvent(REFUND_POSTING)),
            fact(PAYOUT_TIME_QUESTION, durationOfRefundEvent(REFUND_PAYOUT)),
            fact(near("余额", PRICE_BASIS_FORMULA + "|(?:折算|计算)(?:基准|基数)|按什么.{0,4}(?:金额|价格)"),
                    near("余额", PRICE_BASIS_FORMULA)),
            fact(inSameSentence("折算|折成|余额|退款|退费", near(DAILY_RATE, DETAIL_QUESTION + "|(?:吗|么)\\s*$")),
                    near("余额|退款|退费|退订|剩余天数|余期", DAILY_RATE_FORMULA, "[^。;?!,\\r\\n]{0,22}")),
            timing("办结|结案|最终处理|处理完毕|处理完成|最终.{0,6}(?:结果|回复|反馈)|答复结果",
                    "办结|结案|处理完毕|处理完成|最终.{0,6}(?:结果|回复|反馈)|答复结果"),
            timing("核实|核查|响应|受理|首次回复|首次反馈", "核实|核查|响应|受理|首次回复|首次反馈"),
            timing("修复|修好|恢复联网|恢复上网|恢复连网|网络恢复", "修复|修好|恢复联网|恢复上网|恢复连网|网络恢复"),
            timing("补发|送达|寄到|收到(?:电子)?发票|开出(?:电子)?发票|开具(?:电子)?发票|出发票|发票发出|寄修返回|寄回|寄出",
                    "补发|送达|寄到|开具(?:电子)?发票|发票发出|寄回|寄出"),
            timing("迁址|搬迁|迁移|新址开通|重新接通", "迁址|搬迁|迁移|新址开通|重新接通"),
            timing(PENDING_DEVICE_RETURN, "归还|交回"),
            timing("申报|报损|索赔", "申报|报损|索赔"),
            timing("质保|保修", "质保|保修|换新"),
            timing("退换货|无理由退货", "退换货|无理由退货"),
            timing("快照保留|快照有效|保留期", "快照[^。;]{0,12}(?:保留|有效)|保留期"),
            fact(near("降配|新规格|新价格|生效", TIME_QUESTION + "|哪个(?:订阅)?周期|哪一期"),
                    near("降配|新规格|新价格|生效", DURATION + "|下一订阅周期|下周期|到期")),
            fact(near("补偿|赔付|赔偿|服务额度", AMOUNT_QUESTION + "|比例|每小时(?:赔|补)"),
                    near("补偿|赔付|赔偿|服务额度", AMOUNT + "|无补偿|不予赔付")),
            fact(near("维修|检测|更换|迁址|改期|带宽|资费|报价|补发", AMOUNT_QUESTION + "|收费多少|费率"),
                    near("维修|检测|更换|迁址|改期|带宽|资费|报价|补发", AMOUNT + "|免收|免费")),
            fact(near("赠品|退款|退费", "扣(?:多少|多少钱|款标准)|折价|分摊价|扣减"),
                    near("扣款|扣减|折价|分摊价", AMOUNT + "|不扣款")),
            fact(near("退款|退费", "退多少|退款比例|退款金额|百分之多少|退百分之|退几成|能退几成|退多少钱"),
                    near("退款|退费", AMOUNT + "|全额|不支持.{0,8}退款")),
            fact(near("签约带宽|签约速率|测速|实际速率|网速", "多少个百分点|多少百分比|异常阈值|异常比例"),
                    near("签约带宽|签约速率|测速|实际速率|网速", NUMBER + "\\s*(?:%|个百分点)")),
            fact("(?:需要|要|该|必须)(?:先)?(?:提供|提交|准备|带|携带|保留|拍摄|留存|记录).{0,6}(?:什么|哪些|哪几)"
                            + "|(?:提供|准备|保留|提交)(?:哪些|什么).{0,5}(?:材料|信息|资料|凭证|证据)",
                    "(?:提供|准备|保留|提交|凭|拍摄|记录|留存|核对)[^。;]{0,22}"
                            + "(?:编号|单号|流水号|序列号|地址|证据|视频|照片|时间|运单|抬头|邮箱|状态|凭证|结果|清单|包装|信息)")
    );

    private PolicyEvidenceCheck() {
    }

    static List<List<Condition>> requestedConditions(String normalizedQuestion) {
        return Arrays.stream(QUESTION_PARTS.split(normalizedQuestion))
                .map(part -> CONDITIONS.stream().filter(condition -> condition.request().matcher(part).find()).toList())
                .filter(conditions -> !conditions.isEmpty()).toList();
    }

    static List<PolicyHit> supportedEvidence(List<List<Condition>> requirements, List<PolicyHit> candidates) {
        if (requirements.isEmpty() || candidates.isEmpty()) {
            return candidates;
        }
        var evidence = candidates.stream().map(PolicyHit::content).map(KnowledgeBaseService::normalize).toList();
        // Each question part needs one coherent policy excerpt. Facts in separate parts can use different excerpts.
        boolean supported = requirements.stream().allMatch(part -> evidence.stream()
                .anyMatch(text -> part.stream().allMatch(condition -> condition.evidence().matcher(text).find())));
        return supported ? candidates : List.of();
    }

    private static Condition timing(String requestedEvent, String statedEvent) {
        return fact(near(requestedEvent, TIME_QUESTION), near(statedEvent, DURATION));
    }

    private static String durationOfRefundEvent(String events) {
        String event = "(?:" + events + ")";
        // The interval must describe this event, rather than a nearby refund eligibility window.
        return DURATION + "\\s*(?:之内|以内|内|后)?\\s*(?:预计|可|会|将|能)?\\s*"
                + "(?:原?(?:银行卡|信用卡|支付账户|付款账户))?\\s*(?:完成)?\\s*" + event
                + "|" + event + "(?:时限|时效|时间|周期)(?:约为|为|是|约)?\\s*" + DURATION;
    }

    private static Condition trafficAccounting(String scope) {
        // A numeric data allowance by itself says nothing about the traffic included in it.
        return fact(near(scope, TRAFFIC_ACCOUNTING_QUESTION), near(scope, TRAFFIC_ACCOUNTING_EVIDENCE));
    }

    private static Condition namedDetail(String terms) {
        String modalQuestion = "(?:能|可|需要|要)" + NAMED_DETAIL_GAP + "(?:" + terms + ")"
                + NAMED_DETAIL_GAP + "(?:吗|么)\\s*$";
        return fact(near(terms, DETAIL_QUESTION + "|可否") + "|" + modalQuestion + "|(?:" + terms + ")\\s*$",
                terms);
    }

    private static Condition fact(String request, String evidence) {
        return new Condition(Pattern.compile(request), Pattern.compile(evidence));
    }

    private static String near(String first, String second) {
        return near(first, second, "[^。;?!\\r\\n]{0,22}");
    }

    private static String near(String first, String second, String gap) {
        return "(?:" + first + ")" + gap + "(?:" + second + ")|(?:" + second + ")" + gap + "(?:" + first + ")";
    }

    private static String inSameSentence(String topic, String detail) {
        return inSamePart(topic, detail, "。;?!\\r\\n");
    }

    private static String inSamePart(String topic, String detail, String separators) {
        String part = "[^" + separators + "]*";
        return "(?:^|[" + separators + "])(?=" + part + "(?:" + topic + "))" + part + "(?:" + detail + ")";
    }

    record Condition(Pattern request, Pattern evidence) {
    }
}
