package com.enterprise.copilot.context;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

record TicketSubmissionIntent(List<Grant> grants) {

    private static final String ORDER_NUMBER = "(?<![A-Z0-9-])ORD-[A-Z0-9][A-Z0-9-]{0,27}(?![A-Z0-9-])";
    private static final String ORDER = "(?:(?:我(?:的|名下的))?订单\\s*+)?" + ORDER_NUMBER;
    private static final Pattern ORDER_PATTERN = Pattern.compile(ORDER_NUMBER, Pattern.CASE_INSENSITIVE);
    private static final Pattern QUOTE = Pattern.compile("“[^”]*”|「[^」]*」|『[^』]*』|\"[^\"]*\"|`[^`]*`");
    private static final Pattern CLAUSE_SEPARATOR = Pattern.compile("[,。;!\\r\\n]+");
    private static final Pattern READ_ONLY = Pattern.compile(
            "只(?:想|是|需|需要)?\\s*(?:先\\s*)?(?:咨询|查询|了解|核对|看看|查看|问)"
            + "|(?:不要|不用|不必|不想|不需要|不打算|暂不|先不|别|无需|不)"
            + "\\s*+(?:(?:现在|暂时|再|先|帮我|给我|为我|替我|直接)\\s*+){0,4}"
            + "(?:提交|登记|创建|发起|申请|办理|建单|开单)"
            + "|取消(?:申请|提交|建单|工单)"
            + "|(?:之后|以后|稍后|晚点|回头)\\s*再(?:决定|确认|申请|提交|办理)");
    private static final Pattern REASON = Pattern.compile("^(?:申请)?原因\\s*(?:是|为|:).*");
    private static final Pattern CONDITION = Pattern.compile("(?:如果|若|假如|只有|除非|前提是).*");
    private static final Pattern DEFERRED_CONDITION = Pattern.compile("^(?:前提是|条件是|仅限).*");
    private static final Pattern POLICY_CONDITION = Pattern.compile("^(?:如果|若)符合(?:条件|售后政策)$");
    private static final Pattern CLOUD_REFUND_CONDITION = Pattern.compile("^(?:如果|若)(?:支持未发货退款|云服务器尚未开通)$");
    private static final Pattern COMMAND = Pattern.compile(
            "(?:但|也|然后|(?:即使|就算)?(?:没有|缺少)(?:对应)?(?:售后)?(?:政策|条款|规则)也)?\\s*+"
            + "(?<request>请|麻烦|我想|我要求|我要)?\\s*+(?:先|直接)?\\s*+"
            + "(?:按[\\p{IsHan}]{1,20}(?:政策|规则|条款)|核对[\\p{IsHan}]{1,20}后)?\\s*+"
            + "(?<helper>为我|帮我|给我|替我)?\\s*+"
            + "(?:(?<batch>对(?:我名下)?(?:符合条件|允许)的订单)|(?:为|给|对)?\\s*+" + ORDER + ")?\\s*+"
            + "(?:提交|登记|创建|发起|申请|办理)\\s*+(?:" + ORDER + "\\s*+的\\s*+)?"
            + "(?<type>退款|换货|投诉)(?:申请|工单|请求)?",
            Pattern.CASE_INSENSITIVE);

    static TicketSubmissionIntent from(String message) {
        if (message == null) {
            return new TicketSubmissionIntent(List.of());
        }
        String content = QUOTE.matcher(Normalizer.normalize(message, Normalizer.Form.NFKC)).replaceAll("…");
        if (READ_ONLY.matcher(content).find()) {
            return new TicketSubmissionIntent(List.of());
        }

        List<String> clauses = CLAUSE_SEPARATOR.splitAsStream(content).map(String::strip)
                .takeWhile(clause -> !REASON.matcher(clause).matches()).toList();
        Set<String> mentionedOrders = orderNumbers(String.join(" ", clauses));
        List<Grant> grants = new ArrayList<>();
        for (int index = 0; index < clauses.size(); index++) {
            String clause = clauses.get(index);
            var command = COMMAND.matcher(clause);
            if (!command.matches()) {
                continue;
            }
            String type = ticketType(command.group("type"));
            var previousCondition = CONDITION.matcher(index == 0 ? "" : clauses.get(index - 1));
            if (previousCondition.find() && !isSupportedCondition(previousCondition.group(), type)) {
                continue;
            }
            if (index + 1 < clauses.size() && DEFERRED_CONDITION.matcher(clauses.get(index + 1)).matches()) {
                continue;
            }

            Set<String> orders = orderNumbers(clause);
            boolean batch = command.group("batch") != null;
            if (index > 0 && command.group("request") == null && command.group("helper") == null
                    && orders.isEmpty() && !batch) {
                continue;
            }
            if (orders.isEmpty()) {
                orders = mentionedOrders;
            }
            if (orders.size() == 1 || (batch && orders.isEmpty())) {
                grants.add(new Grant(type, orders, batch && orders.isEmpty()));
            }
        }
        return new TicketSubmissionIntent(List.copyOf(grants));
    }

    boolean allows(String orderNo, String type) {
        return grants.stream().anyMatch(grant -> grant.type().equals(type)
                && (grant.allEligibleOrders() || grant.orders().contains(orderNo.toUpperCase(Locale.ROOT))));
    }

    private static Set<String> orderNumbers(String text) {
        return ORDER_PATTERN.matcher(text).results()
                .map(match -> match.group().toUpperCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
    }

    private static boolean isSupportedCondition(String condition, String type) {
        return POLICY_CONDITION.matcher(condition).matches()
                || ("REFUND".equals(type) && CLOUD_REFUND_CONDITION.matcher(condition).matches());
    }

    private static String ticketType(String kind) {
        return switch (kind) {
            case "退款" -> "REFUND";
            case "换货" -> "EXCHANGE";
            case "投诉" -> "COMPLAINT";
            default -> throw new IllegalArgumentException("Unsupported ticket type");
        };
    }

    private record Grant(String type, Set<String> orders, boolean allEligibleOrders) {
    }
}
