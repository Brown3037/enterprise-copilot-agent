package com.enterprise.copilot.context;

import java.util.List;
import java.util.regex.Pattern;

final class HumanHandoffIntent {

    private static final String SUPPORT = "(?:人工(?:客服|坐席|服务)?|真人客服)";
    private static final String ACTION = "(?:转(?:接|给|到)?\\s*+" + SUPPORT + "(?:处理)?"
            + "|(?:找|联系)(?:一个|一位|个)?\\s*+" + SUPPORT
            + "|(?:让)?\\s*+" + SUPPORT + "(?:来)?(?:处理|跟进))";
    private static final Pattern REQUEST = Pattern.compile(
            "(?:然后|接着|也)?\\s*+(?:请|麻烦|我想要?|我要|我希望|我需要|我?只想)?\\s*+"
            + "(?:帮我|给我|为我|替我)?\\s*+(?:直接|先|现在|马上|立刻)?\\s*+"
            + ACTION + "(?:一下|吧)?"
            + "|(?:我想要?|我要|我需要)\\s*+" + SUPPORT
            + "|(?:能|可以|能不能)\\s*+(?:帮我|给我|为我)\\s*+" + ACTION + "(?:一下)?吗?\\??");
    private static final Pattern CANCEL = Pattern.compile(
            "(?:但|还是)?\\s*+(?:请|我)?\\s*+(?:先|暂时|现在)?\\s*+"
            + "(?:不要|不用|不想|不需要|不必|不|别|无需)\\s*+"
            + "(?:再|先|帮我|直接)?\\s*+" + ACTION + "(?:了|吧)?");
    private static final Pattern CONDITION = Pattern.compile("(?:如果|若|假如|等到|除非|前提是).*");
    private static final Pattern AFTER_ORDER_LOOKUP = Pattern.compile(
            "(?:请\\s*+)?先\\s*+(?:查看|查询|核对|查)\\s*+订单[^?…]+?(?<handoff>(?:然后|接着).+)");

    private HumanHandoffIntent() {
    }

    static boolean isRequested(String text) {
        List<String> clauses = ChatIntentText.clauses(text).toList();
        boolean requested = false;
        String previousClause = "";
        for (String clause : clauses) {
            if (CANCEL.matcher(clause).matches()) {
                return false;
            }
            if (!CONDITION.matcher(previousClause).find() && isDirectRequest(clause)) {
                requested = true;
            }
            previousClause = clause;
        }
        return requested;
    }

    private static boolean isDirectRequest(String clause) {
        if (REQUEST.matcher(clause).matches()) {
            return true;
        }
        var sequence = AFTER_ORDER_LOOKUP.matcher(clause);
        return sequence.matches() && !CONDITION.matcher(clause).find()
                && REQUEST.matcher(sequence.group("handoff")).matches();
    }
}
