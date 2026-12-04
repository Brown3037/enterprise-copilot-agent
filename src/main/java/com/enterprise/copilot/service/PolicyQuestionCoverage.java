package com.enterprise.copilot.service;

import com.enterprise.copilot.service.PolicyEvidenceCheck.Condition;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Checks specific alterations to a policy process, including requests outside the typed rules. */
final class PolicyQuestionCoverage {

    private static final Pattern CLAUSE = Pattern.compile("[。;!?，,：:\\r\\n]+");
    private static final Pattern INQUIRY = Pattern.compile(
            "是否|能否|可否|能不能|可不可以|允不允许|会不会|要不要|有没有|有无|还是|(?:吗|么)\\s*$");
    private static final Pattern REQUEST_LEAD_IN = Pattern.compile(
            "^.{1,32}?(?:之前|之后|以前|以后|期间|前|后|时)\\s*(?=是否|能否|可否|能不能|可以|会不会|要不要|仍然)");
    private static final Pattern DECISION = Pattern.compile(
            "可以|允许|支持|不得|不可|不能|不予|不会|只能|仅限|必须|需要|应当|无需|须|可(?=[^能])|由.{1,10}(?:提交|办理|处理|签发)");
    private static final Pattern UNRESOLVED = Pattern.compile(
            "(?:核对|核验|确认|判断|评估|查询|查看).{0,12}(?:是否|能否|可否|会不会)");
    private static final Pattern BOILERPLATE = Pattern.compile(
            "售后政策|服务协议|政策|条款|规定|流程|业务|是否|能否|可否|能不能|可不可以|允不允许|会不会|要不要"
                    + "|有没有|有无|还是|可以|允许|必须|需要|这样|这种|这个|这笔|他们|我们|它|吗|么|请|系统");
    private static final List<Alteration> ALTERATIONS = List.of(
            alteration("委托|代办|代签|代为|找人代|代理人|第三方办理",
                    "委托|代办|代签|代为|代理人|授权代表|第三方办理|(?:必须|仅限|须由).{0,6}(?:本人|亲自)"),
            alteration("替代|代替|取代|改用|换用|改填|替换为|换成", "替代|代替|取代|改用|换用|改填|替换为|换成"),
            alteration("合并|共用|合用|共开|合箱|批量|集中办理|并行",
                    "合并|共用|合用|共开|合箱|批量|集中办理|并行|(?:必须|仅能|应当|须).{0,8}(?:分开|分别)"),
            alteration("省略|跳过|略过|免交|免填|豁免|免于|无须提交|无需提交",
                    "省略|跳过|略过|免交|免填|豁免|免于|无须|无需|必须|仍须"),
            alteration("自动(?!续费|续订|扣款)|默认(?:切换|继承|延长|保留|恢复|改写|覆盖)",
                    "自动(?!续费|续订|扣款)|默认|(?:必须|仅可|只能|须由).{0,6}(?:手动|人工)"),
            alteration("撤回|撤销|撤掉|中止|中途暂停|续跑|重新发起",
                    "撤回|撤销|撤掉|中止|暂停|续跑|重新发起|继续(?:执行|处理)"),
            alteration("沿用|继续保留|仍然保留|不变|顺延|继续有效",
                    "沿用|继续保留|仍然保留|不变|顺延|继续有效|失效|重新(?:提交|确认|申请|核验)"),
            alteration("自选|指定|任选|锁定|绑定至|限定(?:在|为|于)",
                    "自选|指定|任选|锁定|绑定至|限定|仅限|不得选择"));

    private PolicyQuestionCoverage() {
    }

    static List<Condition> requested(String questionPart, List<Condition> explicitConditions) {
        var conditions = new ArrayList<Condition>();
        for (String clause : CLAUSE.split(questionPart)) {
            if (!INQUIRY.matcher(clause).find() || explicitConditions.stream()
                    .anyMatch(condition -> condition.request().matcher(clause).find())) {
                continue;
            }
            // A lead-in can establish the scenario. It cannot stand in for the object of the request.
            String focus = REQUEST_LEAD_IN.matcher(clause.strip()).replaceFirst("");
            var matched = ALTERATIONS.stream().filter(alteration -> alteration.request().matcher(focus).find()).toList();
            if (matched.isEmpty()) {
                continue;
            }
            String object = BOILERPLATE.matcher(focus).replaceAll(" ");
            for (Alteration alteration : matched) {
                object = alteration.request().matcher(object).replaceAll(" ");
            }
            // For “两条线路的验收凭证”, match the document, not the lines that own it.
            Set<Integer> head = KnowledgeBaseService.bigrams(object.substring(object.lastIndexOf('的') + 1));
            Set<Integer> anchors = head.size() >= 3 ? head : KnowledgeBaseService.bigrams(object);
            if (anchors.size() >= 3) {
                conditions.add(new Condition(INQUIRY, evidence -> supports(evidence, matched, anchors)));
            }
        }
        return conditions;
    }

    private static boolean supports(String evidence, List<Alteration> alterations, Set<Integer> anchors) {
        for (String clause : CLAUSE.split(evidence)) {
            if (!DECISION.matcher(clause).find() || UNRESOLVED.matcher(clause).find()) {
                continue;
            }
            var candidate = KnowledgeBaseService.bigrams(clause);
            long shared = anchors.stream().filter(candidate::contains).limit(2).count();
            if (shared >= 2 && alterations.stream().allMatch(alteration -> alteration.evidence().matcher(clause).find())) {
                return true;
            }
        }
        return false;
    }

    private static Alteration alteration(String request, String evidence) {
        return new Alteration(Pattern.compile(request), Pattern.compile(evidence));
    }

    private record Alteration(Pattern request, Pattern evidence) {
    }
}
