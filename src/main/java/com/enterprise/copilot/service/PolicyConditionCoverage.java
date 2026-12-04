package com.enterprise.copilot.service;

import com.enterprise.copilot.service.PolicyEvidenceCheck.Condition;

import java.util.List;
import java.util.regex.Pattern;

/** Binds an explicit policy decision to the requested action, object, and business context. */
final class PolicyConditionCoverage {
    private static final String SEGMENT = "[^。;?!，,\\r\\n]{0,14}";
    private static final String CLAIM_GAP =
            "(?:(?!是否|能否|可否|会不会)[^。;?!，,\\r\\n]){0,18}";
    private static final String DECISION =
            "(?<!是否)(?<!能否)(?<!可否)(?:允许|支持|禁止|不得|不可|不能|不予|不允许|仅限|只限|只能|不能够"
                    + "|(?:可(?:以)?)(?!能)|必须|务必|请(?:先|勿|不要)|应当|应先|应|需要|须|需|无需|不用|不必|会|不会|将)";
    private static final Pattern QUESTION = Pattern.compile(
            "吗\\s*$|么\\s*$|是否|能否|可否|有没有|有无|能不能|可不可以|允不允许|会不会|还是|要不要"
                    + "|多久|多长时间|什么时候|什么(?:规定|条件|要求)|哪些(?:规定|条件|要求)|如何|怎么");
    private static final String RENEWAL = "续费|续订|续约";
    private static final String TRAFFIC = "流量|用量";
    private static final String VENDOR_TRAFFIC =
            "(?:厂商|供应商|服务商|平台|系统)(?:侧|服务)?(?:异常|故障|触发|产生|引起|导致)|异常(?:流量|请求)";
    private static final String ACCOUNTING_EXCLUSION =
            "(?:扣除|扣掉|剔除|排除|不计入|不统计|不扣除|照常计入|仍(?:然)?计入)|(?:不算|另算|单独计算)";
    private static final String DATA = "数据|(?:客户|用户|本地|设备|磁盘|硬盘|已有)(?:的)?(?:文件|配置)|磁盘|硬盘";
    private static final String SPEED_TEST = "测速|(?:带宽|速率)(?:达标)?(?:核验|复核|测试)";
    private static final String QUIET_NETWORK =
            "(?:停止|关掉|关闭|停掉|暂停|清空|隔离)[^。;?!，,\\r\\n]{0,9}(?:流量|传输|下载|业务)|停流|空载";
    private static final String WAIT = "等待|间隔|静置|等(?=多久|多长|多少|至少|不少于|\\s*\\d)";
    private static final String WAIT_LIMIT =
            "(?:\\d+(?:\\.\\d+)?|[零一二两三四五六七八九十百半]+)\\s*(?:个)?(?:秒(?:钟)?|分(?:钟)?|小时)";
    private static final String NO_WAIT = "无需等待|无须等待|不用等待|(?:可|可以|允许)立即(?:开始|测速|测试)";
    private static final String MANUAL_RENEWAL = "(?:手动|手工|自行|自己)续(?:费|订|约)";
    private static final String CLOCK_POINT =
            "(?:\\d{1,2}:[0-5]\\d|(?:\\d{1,2}|[零〇一二两三四五六七八九十]{1,3})(?:点|时)(?:[0-5]?\\d分)?)";
    private static final String CLOCK_CUTOFF =
            CLOCK_POINT + "(?:之前|以前|前|为止|截止)|(?:截止(?:至|到)?|最晚|最迟|截至|不晚于)"
                    + "[^。;?!，,\\r\\n]{0,10}" + CLOCK_POINT;
    private static final String COMPLAINT = "投诉|申诉|COMPLAINT";
    private static final String MERGE_REQUEST = "合并|并单|归并|合成一(?:张|个|单)|(?:重复|两张|多张|多笔)"
            + "[^。;?!，,\\r\\n]{0,10}分别(?:受理|处理|核实)|(?:分别|分开)(?:受理|处理)(?:投诉|工单)";
    private static final String MERGING_TICKETS =
            "(?:合并|归并)(?:为一(?:张|个|单)|处理|受理|(?:[这此几两多]张)?(?:投诉)?工单|(?=[。;?!，,\\r\\n]|$))"
                    + "|并单|合成一(?:张|个|单)|(?:工单|投诉)(?:必须|须|应当|应)(?:分别|分开)(?:受理|处理)";
    private static final String GIFT = "赠品|赠送品|随单礼品";
    private static final String PACKAGE_STATE =
            "原封|未(?:启|拆|开)封|拆封|开封|拆过|开过|外包装|包装(?:状态|完好|完整)";
    private static final String GIFT_PRESERVATION = "(?:" + GIFT + ")(?:的包装)?\\s*(?:" + DECISION
            + ")\\s*(?:保持|保留|处于|维持|要求|满足)?\\s*(?:原封|未(?:启|拆|开)封|包装(?:完好|完整)|外包装完好)"
            + "|(?:" + GIFT + ")(?:已|若|如|已经)?(?:拆封|开封|拆过|开过)[^。;?!，,\\r\\n]{0,10}"
            + "(?:不影响|可(?:以)?|不得|会导致|不支持)(?:整套)?退货";

    private static final List<ScopedRequirement> REQUIREMENTS = List.of(
            decision("换新|换货|替换设备|更换(?:全新)?设备",
                    localPair("指定|挑选|自选|选择|锁定|沿用|固定|限于|必须同一",
                            "(?:生产|制造|出厂|替换)(?:批号|批次)|指定批次|同一批(?:号|次)")),
            objectDecision(RENEWAL,
                    "(?:其他|其余|另一(?:笔|张|个)?|关联|别的)[^。;?!，,\\r\\n]{0,8}(?:" + RENEWAL + "|扣款|订阅|订单)",
                    "暂停|中止|停扣|停止|冻结|拦截|暂缓|继续扣款|照常扣款|仍会扣款"),
            rule(COMPLAINT, MERGE_REQUEST, scopedClaim(COMPLAINT, stated(MERGING_TICKETS))),
            rule(inSentence(TRAFFIC, VENDOR_TRAFFIC), ACCOUNTING_EXCLUSION + "|(?:扣掉|减掉)这部分[^。;?!，,\\r\\n]{0,5}再算",
                    scopedClaim(VENDOR_TRAFFIC, localPair(TRAFFIC, ACCOUNTING_EXCLUSION))),
            objectDecision("检测|诊断|验机|送检|维修", DATA, "清空|清除|抹除|删除|擦除|格式化|恢复出厂"),
            objectDecision("检测|诊断|验机|送检|维修", DATA, "保留"),
            objectDecision("检测|诊断|验机|送检|维修", DATA, "备份"),
            objectDecision("余额|余款|结余", "余额|余款|结余",
                    "限定|仅(?:用于|限用于|可用于)|适用(?:范围|产品)|抵扣?|冲抵|跨产品|通用|用(?:于|在)[^。;?!，,\\r\\n]{0,6}"
                            + "(?:云服务器|云服务|软件|订阅|续费|其他产品)"),
            decision("补发|补寄|缺件|缺(?:少)?配件",
                    localPair("停工|停产|误工|工时|业务损失|造成(?:的)?损失", "补偿|赔偿|赔付|补贴")),
            decision("改期|改约|改时间|重新(?:排期|安排)|施工(?:排期|预约)",
                    localPair("保留|沿用|仍(?:然)?由|继续由|更换|换|调整|改派|重新指派",
                            "(?:这批|原(?:来(?:的)?|有(?:的)?)?|同一(?:个|批|组)?|之前(?:的)?)"
                                    + "(?:施工人员|班组|施工队|施工团队|安装人员|工程师)|施工(?:班组|人员|队伍|团队)")),
            rule("发票|开票", localPair("拆分|拆开|分拆|分开|分别|多开|分摊|不同抬头",
                            "(?:开|开具|发)(?:两|多|几|[2-9])(?:份|张)|发票|开票|不同抬头|多个抬头"),
                    scopedClaim("发票|开票", stated(
                            "(?:拆分|分拆|分别|分开)(?:开具|开票|开)(?:[^。;?!，,\\r\\n]{0,12}发票)?"
                                    + "|(?:拆成|拆分为|开具)(?:两|多|[2-9])(?:张|份)(?:电子)?发票"
                                    + "|仅(?:能|可|支持)开(?:具)?(?:一|1)(?:张|份)(?:电子)?发票"))),
            rule("退货|退回|退换|寄回", localPair(GIFT, PACKAGE_STATE),
                    scopedClaim("退货|退回|退换|寄回", GIFT_PRESERVATION)),
            rule(inSentence(SPEED_TEST, QUIET_NETWORK), WAIT,
                    scopedClaim(SPEED_TEST, localPair(QUIET_NETWORK, localPair(WAIT, WAIT_LIMIT) + "|" + NO_WAIT))),
            decision("中断|宕机|掉线|不可用", localPair("累计|累加|合计|合并|叠加|归并|分别计算|独立计算|计作一次",
                    "时长|中断|宕机|故障|区间|时间|服务额度|补偿")),
            decision("寄修|维修|送修", "自提|自取|不(?:用|走)邮寄|跳过邮寄|"
                    + localPair("前台|门店|现场|到店|维修(?:点|中心)", "取走|取回|领取|提货|取件|领回")),
            decision("归还|交回|退还|送还|交还", "恢复出厂(?:设置)?|重置(?:配置|设置)|"
                    + localPair("清空|清除|擦除|删除|抹除|还原|初始化", "配置|设置|数据")),
            rule(MANUAL_RENEWAL, CLOCK_CUTOFF, scopedClaim(MANUAL_RENEWAL, CLOCK_CUTOFF)));

    private PolicyConditionCoverage() {
    }

    static List<Condition> requested(String part, String precedingPart) {
        if (!QUESTION.matcher(part).find()) {
            return List.of();
        }
        String context = precedingPart + "," + part;
        return REQUIREMENTS.stream()
                .filter(rule -> rule.scope().matcher(context).find())
                .map(ScopedRequirement::condition)
                .filter(condition -> condition.request().matcher(part).find())
                .toList();
    }

    private static ScopedRequirement decision(String scope, String detail) {
        return rule(scope, detail, scopedClaim(scope, stated(detail)));
    }

    private static ScopedRequirement objectDecision(String scope, String object, String action) {
        String detail = localPair(object, action);
        String declaredEffect = "(?:" + object + ")" + CLAIM_GAP + "(?:" + DECISION + ")" + CLAIM_GAP
                + "(?:" + action + ")";
        return rule(scope, detail, scopedClaim(scope, stated(detail) + "|" + declaredEffect));
    }

    private static String stated(String detail) {
        return linked(detail, DECISION, CLAIM_GAP);
    }

    private static ScopedRequirement rule(String scope, String request, String evidence) {
        return new ScopedRequirement(Pattern.compile(scope),
                new Condition(Pattern.compile(request), Pattern.compile(evidence)));
    }

    private static String localPair(String first, String second) {
        return linked(first, second, SEGMENT);
    }

    private static String linked(String first, String second, String gap) {
        return "(?:(?:" + first + ")" + gap + "(?:" + second + ")|(?:" + second + ")" + gap + "(?:" + first + "))";
    }

    private static String inSentence(String context, String condition) {
        String sentence = "[^。;?!\\r\\n]*";
        return "(?:^|[。;?!\\r\\n])(?=" + sentence + "(?:" + context + "))" + sentence + "(?:" + condition + ")";
    }

    private static String scopedClaim(String scope, String claim) {
        String start = "(?:^|[。;?!，,\\r\\n])";
        String segment = "[^。;?!，,\\r\\n]*";
        // A comma can connect a condition to its consequence only when the lead-in establishes applicability.
        String leadIn = segment + "(?:" + scope + ")" + SEGMENT + "(?:时|前|后|期间|情况下|情形下)\\s*[,，]";
        return start + "(?:(?=" + segment + "(?:" + scope + "))" + segment + "|" + leadIn + segment + ")"
                + "(?:" + claim + ")";
    }

    private record ScopedRequirement(Pattern scope, Condition condition) {
    }
}
