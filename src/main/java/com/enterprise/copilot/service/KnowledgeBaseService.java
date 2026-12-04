package com.enterprise.copilot.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.copilot.entity.BizOrder;
import com.enterprise.copilot.mapper.BizOrderMapper;
import com.enterprise.copilot.service.PolicyCorpus.ProductFamily;
import com.enterprise.copilot.service.PolicyCorpus.Rule;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
@RequiredArgsConstructor
public class KnowledgeBaseService {

    public static final String NO_POLICY_EVIDENCE =
            "当前售后政策缺少足够依据来核验您问到的条件。请联系人工客服，提供订单号和需要核验的问题。本次未创建工单。";
    private static final double CONFIDENCE_THRESHOLD = 0.65;
    private static final double SHARED_TOPIC_BONUS = 0.20;
    private static final int VECTOR_TOP_K = 5;
    private static final int RESULT_LIMIT = 2;
    private static final BigDecimal WORKFLOW_REVIEW_AMOUNT = new BigDecimal("5000.00");
    private static final Pattern ORDER_NUMBER = Pattern.compile("\\bORD-[A-Z0-9][A-Z0-9-]{0,27}\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern QUANTITY = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*(天|日|年|小时|GB|%)");
    private static final Pattern HARDWARE_ORDER_DETAILS = Pattern.compile("签收|外包装|物流|装箱|激活绑定");
    private static final Pattern RENEWAL_BILLING_DETAILS = Pattern.compile("对账|账单|扣款|入账|(?:支付|交易)流水");
    private static final String RESCHEDULING =
            "改期|改(?:约|时间)|重新(?:安排|预约|选择)|另约|改到|换(?:个)?时间|延后|推迟|调整(?:排期|预约|时间)";
    private static final String INSTALLATION_RESCHEDULING = RESCHEDULING
            + "|(?:新|调整后(?:的)?)(?:上门|施工)(?:时间|日期|时段|窗口)";
    private static final List<List<String>> ACTIONS = List.of(
            List.of("退款", "退货", "退掉", "退费", "退订", "REFUND"),
            List.of("换货", "换新", "更换", "EXCHANGE"),
            List.of("投诉", "人工评估", "COMPLAINT"));
    private static final List<List<String>> STATES = List.of(
            List.of("待发货", "未发货", "还没发货", "没发货", "未开通", "还没开通", "尚未开通", "PENDING_SHIP"),
            List.of("已发货", "已开通", "已经发货", "开通后", "SHIPPED"),
            List.of("已完成", "已经完成", "完成了", "施工完成", "完工", "COMPLETED"),
            List.of("签收", "未激活", "外包装"),
            List.of("质保", "故障", "换新"));
    private static final List<String> POLICY_TOPICS = List.of(
            "政策", "质保", "保修", "售后", "无理由",
            "自动续订", "自动续费", "降配", "重复扣款", "迁移预约", "快照", "额度补偿", "发票",
            "无法开机", "无法启动", "运输损伤", "缺少配件", "缺配件", "赠品", "序列号不符", "寄修", "过保",
            "施工改期", "施工预约", "迁址", "断网", "报障", "测速", "签约带宽", "归还设备", "设备归还");
    private static final List<PolicyTopic> TOPIC_ALIASES = List.of(
            new PolicyTopic(ProductFamily.HARDWARE, "签收|收货|到货", "退货|退换|换货|换一[台件套]",
                    "激活绑定|未激活|没激活|外包装|包装完好|原封|未拆封"),
            new PolicyTopic(ProductFamily.HARDWARE, "开箱|包装清单|装箱|随箱|盒[里内]|箱[里内]",
                    "配件|适配器|电源线|附件", "缺少|缺件|缺失|遗漏|没有|漏装|漏掉|补[发寄]|少了|缺了"),
            new PolicyTopic(ProductFamily.CLOUD, "续费|续订|续约",
                    "重复(?:扣款|入账|支付)|(?:两|二|2)(?:笔|条|次)(?:扣款|支付|交易|入账)|(?:扣了|付了)(?:两|二|2)次"),
            new PolicyTopic(ProductFamily.DEDICATED, "断网|断线|掉线|(?:无法|不能)(?:联网|连网|上网)|连不上网|上不了网",
                    "报修|报障|排查|线路编号|指示灯|告警灯|故障开始时间"),
            new PolicyTopic(ProductFamily.CLOUD, "快照|磁盘恢复点", "恢复|备份|回滚|保留期|有效期|过期"),
            new PolicyTopic(ProductFamily.HARDWARE, "赠品|随单赠送|下单赠送", "退货|退回|寄回|退换",
                    "主商品|主设备|主件|整套|随订单|随单|订单赠品"));
    private static final List<PolicyTopic> SUPPLEMENTAL_TOPIC_ALIASES = List.of(
            new PolicyTopic(ProductFamily.HARDWARE, "首次|第一次|初次|首启", "通电|上电|开机|启动",
                    "(?:无法|不能)(?:启动|开机)|(?:通电|上电|开机|启动)(?:后)?(?:没反应|无反应|无响应|失败)|不开机|开不了机"),
            new PolicyTopic(ProductFamily.CLOUD, "自动(?:续订|续费|扣款)",
                    "关(?:闭|掉)|取消|停止|停用|不(?:再|想)?自动|手动续(?:订|费)"),
            new PolicyTopic(ProductFamily.CLOUD, "迁移", "预约|任务编号|时间窗口", RESCHEDULING),
            new PolicyTopic(ProductFamily.DEDICATED, "施工|安装|新装", "上门|进场|施工预约|施工排期",
                    INSTALLATION_RESCHEDULING),
            new PolicyTopic(ProductFamily.DEDICATED, "迁址|搬迁|迁(?:到|至|往|入)|移机|迁移(?:线路|专线)",
                    "已开通|在用|新(?:的)?(?:地址|址|办公(?:室|点)|园区)|线路编号|(?:另一|新)(?:栋|处|个)(?:楼|园区|办公室)"),
            new PolicyTopic(ProductFamily.DEDICATED, "测速|网速|实测(?:速率|速度)|实际(?:速率|速度|带宽)|签约(?:带宽|速率|值)|跑不满",
                    "复核|核验|有线|直连|测试时间|测速结果|测试环境"));

    private final PolicyCorpus corpus;
    private final BizOrderMapper orders;

    public List<PolicyHit> retrieveRelevantPolicies(String question) {
        return PolicyEvidenceCheck.supportedEvidence(PolicyEvidenceCheck.requestedConditions(normalize(question)),
                retrievePolicyCandidates(question));
    }

    List<PolicyHit> retrievePolicyCandidates(String question) {
        return retrieve(question, Set.of());
    }

    public PolicyContext buildRagContext(String question, String userId) {
        String normalized = normalize(question);
        if (isTicketStatusQuery(normalized)) {
            return new PolicyContext(false, "");
        }
        var conditions = PolicyEvidenceCheck.requestedConditions(normalized);
        if (conditions.isEmpty() && !requiresPolicy(normalized)) {
            return new PolicyContext(false, "");
        }
        return buildRagContext(question, userId, conditions);
    }

    public Optional<PolicyContext> buildSpecificPolicyContext(String question, String userId) {
        String normalized = normalize(question);
        if (isTicketStatusQuery(normalized)) {
            return Optional.empty();
        }
        var conditions = PolicyEvidenceCheck.requestedConditions(normalized);
        return conditions.isEmpty() ? Optional.empty() : Optional.of(buildRagContext(question, userId, conditions));
    }

    private PolicyContext buildRagContext(String question, String userId,
                                          List<List<PolicyEvidenceCheck.Condition>> conditions) {
        List<BizOrder> ownedOrders = findOwnedOrders(question, userId);
        Set<ProductFamily> orderFamilies = ownedOrders.stream()
                .map(order -> ProductFamily.forProduct(order.getProductName()))
                .filter(family -> family != ProductFamily.OTHER)
                .collect(Collectors.toSet());
        String orderFacts = ownedOrders.stream()
                .map(order -> order.getProductName() + " " + order.getStatus())
                .collect(Collectors.joining(" "));
        String retrievalQuery = ORDER_NUMBER.matcher(question).replaceAll("订单") + " " + orderFacts;
        var evidence = PolicyEvidenceCheck.supportedEvidence(conditions, retrieve(retrievalQuery, orderFamilies));
        return new PolicyContext(true, formatEvidence(evidence));
    }

    public String buildWorkflowRagContext(String question, String userId, boolean listOrders) {
        if (!listOrders) {
            PolicyContext targeted = buildRagContext(question, userId);
            return targeted.needsPolicy() ? targeted.evidence() : formatEvidence(retrieveRelevantPolicies(question));
        }
        List<BizOrder> ownedOrders = orders.selectList(Wrappers.<BizOrder>lambdaQuery()
                        .select(BizOrder::getUserId, BizOrder::getProductName, BizOrder::getStatus)
                        .eq(BizOrder::getUserId, userId))
                .stream().filter(order -> userId.equals(order.getUserId())).toList();
        // Use matching policy clauses for every represented order type and status in a batch.
        return corpus.snapshot().rules().stream()
                .filter(rule -> ownedOrders.stream().anyMatch(order -> matchesOrder(rule, order)))
                .map(Rule::document).distinct()
                .map(document -> citation(document.getMetadata()) + " " + document.getText())
                .collect(Collectors.joining("\n\n"));
    }

    public Optional<String> ticketRestriction(BizOrder order, String ticketType) {
        Optional<Rule> matching = corpus.snapshot().rules().stream()
                .filter(rule -> ticketType.equals(rule.ticketType()) && matchesOrder(rule, order))
                .max(Comparator.comparing(Rule::decision));
        if (matching.isEmpty()) {
            return Optional.of("当前政策缺少适用的自助建单条款，请联系人工客服确认。");
        }
        Rule rule = matching.get();
        return switch (rule.decision()) {
            case ALLOW -> Optional.empty();
            case REVIEW -> Optional.of("申请条件需人工核验。依据 " + citation(rule.document().getMetadata())
                    + " " + rule.document().getText());
            case DENY -> Optional.of("当前政策不支持该自助申请。依据 " + citation(rule.document().getMetadata())
                    + " " + rule.document().getText());
        };
    }

    public Optional<String> workflowManualReview(BizOrder order) {
        if (ProductFamily.forProduct(order.getProductName()) == ProductFamily.DEDICATED) {
            return Optional.of("企业专线订单需转人工核对。");
        }
        if (order.getAmount().compareTo(WORKFLOW_REVIEW_AMOUNT) >= 0) {
            return Optional.of("订单实付金额达到 5000 元，需转人工核对。");
        }
        return Optional.empty();
    }

    private static boolean matchesOrder(Rule rule, BizOrder order) {
        return rule.family() == ProductFamily.forProduct(order.getProductName())
                && (rule.orderStates().contains("ANY") || rule.orderStates().contains(order.getStatus()));
    }

    private static String formatEvidence(List<PolicyHit> evidence) {
        return evidence.stream().map(hit -> citation(hit.metadata()) + " " + hit.content())
                .collect(Collectors.joining("\n\n"));
    }

    public ReloadResult reloadKnowledgeBase() {
        PolicyCorpus.Snapshot snapshot = corpus.reload();
        return new ReloadResult(snapshot.revision(), snapshot.documents().size());
    }

    private List<PolicyHit> retrieve(String question, Set<ProductFamily> orderFamilies) {
        String query = normalize(question);
        Features queryFeatures = Features.from(query);
        if (queryFeatures.bigrams().isEmpty()) {
            return List.of();
        }
        PolicyCorpus.Snapshot snapshot = corpus.snapshot();
        Set<ProductFamily> scopedFamilies = orderFamilies.isEmpty() ? queryFeatures.families() : orderFamilies;
        Set<ProductFamily> families = scopedFamilies.isEmpty() ? inferQueryFamilies(query) : scopedFamilies;
        List<Document> vectorHits = snapshot.store().similaritySearch(SearchRequest.builder().query(query)
                .topK(VECTOR_TOP_K).similarityThreshold(0.0).build());
        Map<String, Double> similarity = new HashMap<>();
        if (vectorHits != null) {
            for (Document document : vectorHits) {
                if (document.getScore() != null) {
                    similarity.put(document.getId(), document.getScore());
                }
            }
        }

        List<PolicyHit> firstPass = topPolicies(snapshot.documents().stream()
                .filter(doc -> families.isEmpty() || families.contains(product(doc)))
                .map(doc -> new RankedPolicy(doc, combinedScore(queryFeatures, families, doc,
                        similarity.getOrDefault(doc.getId(), 0.0)))), RESULT_LIMIT);
        if (firstPass.size() == RESULT_LIMIT) {
            return firstPass;
        }

        List<PolicyTopic> topics = matchedTopics(TOPIC_ALIASES.stream(), query, scopedFamilies);
        List<PolicyHit> hits = firstPass.isEmpty()
                ? topicCandidates(snapshot.documents(), topics, List.of(), queryFeatures, similarity)
                : firstPass;
        if (hits.size() == RESULT_LIMIT) {
            return hits;
        }

        List<PolicyTopic> additionalTopics = matchedTopics(SUPPLEMENTAL_TOPIC_ALIASES.stream(), query, scopedFamilies);
        List<PolicyTopic> requested = Stream.concat(topics.stream(), additionalTopics.stream()).toList();
        if (!hits.isEmpty() && requested.size() < 2) {
            return hits;
        }

        // Keep existing hits first. Extra candidates must cover a different topic confirmed by the question.
        List<PolicyTopic> uncovered = requested.stream()
                .filter(topic -> hits.stream().noneMatch(hit -> matchesTopic(hit.metadata(), hit.content(), topic)))
                .toList();
        if (!hits.isEmpty() && uncovered.size() == requested.size()) {
            return hits;
        }
        List<PolicyHit> supplemental = topicCandidates(snapshot.documents(), uncovered, hits, queryFeatures, similarity);
        return Stream.concat(hits.stream(), supplemental.stream()).toList();
    }

    private static List<PolicyTopic> matchedTopics(Stream<PolicyTopic> topics, String query, Set<ProductFamily> scope) {
        return topics.filter(topic -> scope.isEmpty() || scope.contains(topic.family()))
                .filter(topic -> topic.matches(query)).toList();
    }

    private static List<PolicyHit> topicCandidates(List<Document> documents, List<PolicyTopic> topics,
                                                    List<PolicyHit> existing, Features query,
                                                    Map<String, Double> similarity) {
        if (topics.isEmpty()) {
            return List.of();
        }
        return topPolicies(documents.stream()
                .filter(doc -> existing.stream().noneMatch(hit -> hit.metadata().get("clause")
                        .equals(doc.getMetadata().get("clause"))))
                .filter(doc -> topics.stream().anyMatch(topic -> matchesTopic(doc.getMetadata(), doc.getText(), topic)))
                .map(doc -> new RankedPolicy(doc, combinedScore(query, Set.of(product(doc)), doc,
                        similarity.getOrDefault(doc.getId(), 0.0)) + SHARED_TOPIC_BONUS)), RESULT_LIMIT - existing.size());
    }

    private static boolean matchesTopic(Map<String, Object> metadata, String text, PolicyTopic topic) {
        return topic.family().name().equals(metadata.get("product")) && topic.matches(normalize(text));
    }

    private static List<PolicyHit> topPolicies(Stream<RankedPolicy> ranked, int limit) {
        return ranked.filter(hit -> hit.score() >= CONFIDENCE_THRESHOLD)
                .sorted(Comparator.comparingDouble(RankedPolicy::score).reversed()
                        .thenComparing(hit -> hit.document().getId()))
                .limit(limit)
                .map(hit -> new PolicyHit(hit.document().getText(), Math.min(1.0, hit.score()),
                        hit.document().getMetadata()))
                .toList();
    }

    private static double combinedScore(Features query, Set<ProductFamily> families, Document doc, double cosine) {
        Features candidate = Features.from(normalize(doc.getText()));
        double score = 0.60 * cosine + 0.55 * coverage(query.bigrams(), candidate.bigrams());
        if (families.contains(product(doc))) {
            score += 0.42;
        }
        if (overlaps(query.actions(), candidate.actions())) {
            score += 0.20;
        }
        if (overlaps(query.states(), candidate.states())) {
            score += 0.17;
        }
        if (overlaps(query.quantities(), candidate.quantities())) {
            score += 0.18;
        }
        return Math.max(cosine, score);
    }

    private List<BizOrder> findOwnedOrders(String question, String userId) {
        List<String> numbers = ORDER_NUMBER.matcher(question).results()
                .map(match -> match.group().toUpperCase(Locale.ROOT)).distinct().limit(5).toList();
        if (numbers.isEmpty()) {
            return List.of();
        }
        return orders.selectList(Wrappers.<BizOrder>lambdaQuery()
                        .select(BizOrder::getUserId, BizOrder::getProductName, BizOrder::getStatus)
                        .eq(BizOrder::getUserId, userId)
                        .in(BizOrder::getOrderNo, numbers))
                .stream().filter(order -> userId.equals(order.getUserId())).toList();
    }

    private static boolean requiresPolicy(String text) {
        return !groups(text, ACTIONS).isEmpty()
                || POLICY_TOPICS.stream().anyMatch(text::contains)
                || isCloudRenewalBillingQuery(text)
                || Stream.concat(TOPIC_ALIASES.stream(), SUPPLEMENTAL_TOPIC_ALIASES.stream())
                        .anyMatch(topic -> topic.matches(text));
    }

    private static Set<ProductFamily> inferQueryFamilies(String query) {
        // Resolve shorthand from the query before scoring. Order-based policy rules still use canonical product names.
        var families = EnumSet.noneOf(ProductFamily.class);
        if ((query.contains("套件") || query.contains("套装")) && HARDWARE_ORDER_DETAILS.matcher(query).find()) {
            families.add(ProductFamily.HARDWARE);
        }
        if (isCloudRenewalBillingQuery(query)) {
            families.add(ProductFamily.CLOUD);
        }
        return families;
    }

    private static boolean isCloudRenewalBillingQuery(String query) {
        return query.contains("云服务") && query.contains("续费") && RENEWAL_BILLING_DETAILS.matcher(query).find();
    }

    private static boolean isTicketStatusQuery(String text) {
        return text.contains("工单") && (text.contains("查询") || text.contains("状态") || text.contains("进度"))
                && !(text.contains("创建") || text.contains("申请") || text.contains("提交"));
    }

    private static ProductFamily product(Document document) {
        return ProductFamily.valueOf(document.getMetadata().get("product").toString());
    }

    private static String citation(Map<String, Object> metadata) {
        return "[" + metadata.get("source") + " · " + metadata.get("section") + " · " + metadata.get("clause") + "]";
    }

    static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).toUpperCase(Locale.ROOT);
    }

    private static Set<Integer> groups(String text, List<List<String>> alternatives) {
        Set<Integer> hits = new HashSet<>();
        for (int i = 0; i < alternatives.size(); i++) {
            if (alternatives.get(i).stream().anyMatch(text::contains)) {
                hits.add(i);
            }
        }
        return hits;
    }

    private static boolean overlaps(Set<?> first, Set<?> second) {
        return first.stream().anyMatch(second::contains);
    }

    static double coverage(Set<Integer> query, Set<Integer> candidate) {
        return query.stream().filter(candidate::contains).count() / (double) query.size();
    }

    static Set<Integer> bigrams(String normalized) {
        int[] letters = normalized.codePoints().filter(Character::isLetterOrDigit).toArray();
        Set<Integer> bigrams = new HashSet<>();
        for (int i = 1; i < letters.length; i++) {
            bigrams.add(letters[i - 1] * 1_000_003 + letters[i]);
        }
        return bigrams;
    }

    private record Features(Set<ProductFamily> families, Set<Integer> actions, Set<Integer> states,
                            Set<String> quantities, Set<Integer> bigrams) {
        static Features from(String text) {
            Set<ProductFamily> families = new HashSet<>();
            for (ProductFamily family : ProductFamily.values()) {
                if (family.matches(text)) {
                    families.add(family);
                }
            }
            Set<String> quantities = QUANTITY.matcher(text).results()
                    .map(match -> match.group(1) + match.group(2).replace("日", "天"))
                    .collect(Collectors.toSet());
            return new Features(families, groups(text, ACTIONS), groups(text, STATES), quantities,
                    KnowledgeBaseService.bigrams(text));
        }
    }

    private record RankedPolicy(Document document, double score) {
    }

    private record PolicyTopic(ProductFamily family, List<Pattern> requiredTerms) {
        PolicyTopic(ProductFamily family, String... requiredTerms) {
            this(family, Arrays.stream(requiredTerms).map(Pattern::compile).toList());
        }

        boolean matches(String text) {
            return requiredTerms.stream().allMatch(terms -> terms.matcher(text).find());
        }
    }

    public record PolicyHit(String content, double score, Map<String, Object> metadata) {
    }

    public record PolicyContext(boolean needsPolicy, String evidence) {
        public boolean insufficient() {
            return needsPolicy && evidence.isBlank();
        }
    }

    public record ReloadResult(String revision, int chunks) {
    }
}
