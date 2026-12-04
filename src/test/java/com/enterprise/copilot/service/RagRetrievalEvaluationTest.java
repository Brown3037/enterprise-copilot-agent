package com.enterprise.copilot.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.enterprise.copilot.config.RagConfig;
import com.enterprise.copilot.entity.BizOrder;
import com.enterprise.copilot.mapper.BizOrderMapper;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.document.Document;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.IntStream;

import static com.enterprise.copilot.service.KnowledgeBaseService.bigrams;
import static com.enterprise.copilot.service.KnowledgeBaseService.coverage;
import static com.enterprise.copilot.service.KnowledgeBaseService.normalize;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RagRetrievalEvaluationTest {

    private static final int RESULT_LIMIT = 2;
    private static final Path CASES = Path.of("evals", "rag-retrieval-cases.json");
    private static final Path REPORT = Path.of("target", "rag-retrieval-eval.json");
    private static final Set<String> CATEGORIES = Set.of("direct", "paraphrase", "confusable", "no_answer");

    @TempDir
    private Path cacheDirectory;

    private PolicyCorpus.Snapshot snapshot;
    private BizOrderMapper orders;
    private KnowledgeBaseService knowledge;

    @BeforeEach
    void loadDefaultCorpus() {
        var config = new RagConfig();
        var corpus = new PolicyCorpus(new ClassPathResource("docs/after_sales_policy.md"), cacheDirectory,
                config.policyTextSplitter(), config.knowledgeEmbedding("", "", "", ""));
        snapshot = corpus.reload();
        orders = mock(BizOrderMapper.class);
        knowledge = new KnowledgeBaseService(corpus, orders);
    }

    @Test
    void comparesKeywordAndProductionHybridOnHeldOutQuestions() throws IOException {
        var json = new ObjectMapper();
        List<Question> questions = json.readValue(CASES.toFile(), new TypeReference<>() {});
        validateLabels(questions);

        var calibration = questions.stream().filter(question -> question.split().equals("calibration"))
                .map(question -> new KeywordRanking(question, keywordCandidates(question.question()))).toList();
        double keywordThreshold = chooseThreshold(calibration);

        var results = questions.stream().filter(question -> question.split().equals("test")).map(question -> {
            var keyword = atThreshold(keywordCandidates(question.question()), keywordThreshold);
            var hybrid = knowledge.retrievePolicyCandidates(question.question()).stream()
                    .map(hit -> new Match(hit.metadata().get("clause").toString(), hit.score())).toList();
            return new Result(question, keyword, hybrid);
        }).toList();

        var report = new Report(snapshot.revision(), snapshot.documents().size(), snapshot.rules().size(),
                questions.size(), calibration.size(), keywordThreshold, summarize(results, Result::keyword),
                summarize(results, Result::hybrid), results);
        Files.createDirectories(REPORT.getParent());
        json.writerWithDefaultPrettyPrinter().writeValue(REPORT.toFile(), report);
        System.out.printf(Locale.ROOT, "RAG retrieval: keyword threshold=%.2f; keyword=%s; hybrid=%s%n",
                keywordThreshold, report.keyword(), report.hybrid());
    }

    @Test
    void expandedCorpusKeepsTheOriginalTicketDecisions() {
        assertThat(snapshot.rules()).hasSize(7);
        var order = new BizOrder();
        order.setProductName("企业级云服务器年付套餐");
        order.setStatus("PENDING_SHIP");
        assertThat(knowledge.ticketRestriction(order, "REFUND")).isEmpty();
        order.setStatus("SHIPPED");
        assertThat(knowledge.ticketRestriction(order, "REFUND")).hasValueSatisfying(reason ->
                assertThat(reason).contains("CLOUD-ACTIVE-REFUND", "人工核验"));
        order.setProductName("高速企业专线宽带月付包");
        order.setStatus("COMPLETED");
        assertThat(knowledge.ticketRestriction(order, "REFUND")).hasValueSatisfying(reason ->
                assertThat(reason).contains("DEDICATED-COMPLETED", "不支持"));
        assertThat(knowledge.ticketRestriction(order, "COMPLAINT")).isEmpty();
    }

    @Test
    void recognizesNewPolicyTopicsInChat() {
        var context = knowledge.buildRagContext("软件订阅电子发票申请要准备什么？", "U1001");
        assertThat(context.needsPolicy()).isTrue();
        assertThat(context.evidence()).contains("CLOUD-SUBSCRIPTION-INVOICE");
    }

    @Test
    void routesRepairedBlindQuestionsThroughChatPolicyEvidence() throws IOException {
        verifyChatPolicyEvidence("rag-evidence-blind-cases.json", Set.of("BL02", "BL03", "BL04", "BL10", "BL13", "BL15"));
    }

    @Test
    void routesRepairedSecondBlindQuestionsThroughChatPolicyEvidence() throws IOException {
        verifyChatPolicyEvidence("rag-evidence-blind-retest-cases.json",
                Set.of("NB05", "NB11", "NB13", "NB14", "NB16", "NB21", "NB26"));
    }

    @Test
    void routesRepairedThirdBlindQuestionsThroughChatPolicyEvidence() throws IOException {
        verifyChatPolicyEvidence("rag-evidence-blind-round3-cases.json",
                Set.of("RC02", "RC03", "RC05", "RC07", "RC08", "RC10", "RC12", "RC13", "RC18", "RC19", "RC22", "RC27", "RC30"));
    }

    @Test
    void routesRepairedFourthBlindQuestionsThroughChatPolicyEvidence() throws IOException {
        verifyChatPolicyEvidence("rag-evidence-blind-round4-cases.json",
                Set.of("RB01", "RB02", "RB04", "RB06", "RB09", "RB10", "RB11", "RB17",
                        "RB18", "RB19", "RB23", "RB24", "RB25", "RB29", "RB30", "RB31"));
    }

    @Test
    void routesRepairedFifthBlindQuestionsThroughChatPolicyEvidence() throws IOException {
        verifyChatPolicyEvidence("rag-evidence-blind-round5-cases.json",
                Set.of("F501", "F504", "F505", "F506", "F508", "F509", "F510", "F511", "F514", "F517",
                        "F518", "F519", "F523", "F524", "F525", "F529", "F530", "F531", "F532", "F536"));
    }

    @Test
    void routesRepairedSixthBlindQuestionsThroughChatPolicyEvidence() throws IOException {
        verifyChatPolicyEvidence("rag-evidence-blind-round6-cases.json",
                Set.of("SX02", "SX04", "SX06", "SX10", "SX13", "SX15", "SX16", "SX18", "SX22", "SX30", "SX35"));
    }

    @Test
    void routesRepairedSeventhBlindQuestionsThroughChatPolicyEvidence() throws IOException {
        verifyChatPolicyEvidence("rag-evidence-blind-round7-cases.json",
                Set.of("SY01", "SY02", "SY03", "SY04", "SY05", "SY07", "SY08", "SY09", "SY10",
                        "SY15", "SY17", "SY22", "SY23", "SY26", "SY29", "SY30", "SY33"));
    }

    @Test
    void routesRepairedEighthBlindQuestionsThroughChatPolicyEvidence() throws IOException {
        verifyChatPolicyEvidence("rag-evidence-blind-round8-cases.json",
                Set.of("SZ01", "SZ02", "SZ03", "SZ05", "SZ07", "SZ09", "SZ14", "SZ15",
                        "SZ17", "SZ18", "SZ19", "SZ21", "SZ22", "SZ24", "SZ30"));
    }

    @Test
    void topicFallbackRespectsTheOwnedOrderProduct() {
        var mapper = new MapperBuilderAssistant(new MybatisConfiguration(), "BizOrderMapper");
        mapper.setCurrentNamespace(BizOrderMapper.class.getName());
        TableInfoHelper.initTableInfo(mapper, BizOrder.class);
        var order = new BizOrder();
        order.setUserId("U1001");
        order.setOrderNo("ORD-SCOPE42");
        order.setProductName("企业级云服务器");
        order.setStatus("COMPLETED");
        when(orders.selectList(any())).thenReturn(List.of(order));

        String question = "订单 ORD-SCOPE42 的开发板开箱时，包装清单写有原装适配器，盒里却没有。能补发吗？";
        assertThat(knowledge.buildRagContext(question, "U1001").evidence()).doesNotContain("HARDWARE-");
        assertThat(knowledge.buildRagContext(question, "U1002").evidence()).contains("HARDWARE-MISSING-PARTS");
    }

    private void verifyChatPolicyEvidence(String input, Set<String> ids) throws IOException {
        List<RagEvidenceEvaluationTest.Question> blindQuestions = new ObjectMapper().readValue(
                Path.of("evals", input).toFile(), new TypeReference<>() {});
        var repairedQuestions = blindQuestions.stream().filter(question -> ids.contains(question.id())).toList();
        assertThat(repairedQuestions).extracting(RagEvidenceEvaluationTest.Question::id)
                .containsExactlyInAnyOrderElementsOf(ids);
        for (var question : repairedQuestions) {
            var context = knowledge.buildRagContext(question.question(), "U1001");
            assertThat(context.needsPolicy()).as(question.id()).isTrue();
            assertThat(context.insufficient()).as(question.id()).isEqualTo(question.expectedClauseIds().isEmpty());
            if (question.expectedClauseIds().isEmpty()) {
                assertThat(knowledge.buildSpecificPolicyContext(question.question(), "U1001"))
                        .as("Workflow handoff for %s", question.id()).hasValueSatisfying(specific ->
                                assertThat(specific.insufficient()).isTrue());
            }
            for (String clause : question.expectedClauseIds()) {
                assertThat(context.evidence()).as(question.id()).contains(clause);
            }
        }
    }

    @Test
    void keepsTicketStatusLookupAvailableWhenTheCustomerAsksAboutItsProgress() {
        String question = "查询工单 TKT-20261129-1234 的处理进度，什么时候处理完成？";
        assertThat(knowledge.buildRagContext(question, "U1001").needsPolicy()).isFalse();
        assertThat(knowledge.buildSpecificPolicyContext(question, "U1001")).isEmpty();
    }

    private void validateLabels(List<Question> questions) {
        var knownClauses = snapshot.documents().stream().map(RagRetrievalEvaluationTest::clauseId).distinct().toList();
        assertThat(questions).extracting(Question::id).doesNotHaveDuplicates();
        assertThat(questions).extracting(Question::question).doesNotHaveDuplicates();
        assertThat(questions).extracting(Question::split).containsOnly("calibration", "test");
        for (String split : List.of("calibration", "test")) {
            assertThat(questions.stream().filter(question -> question.split().equals(split))
                    .map(question -> question.expectedClauseIds().isEmpty()).toList()).contains(true, false);
        }
        for (Question question : questions) {
            assertThat(question.id()).isNotBlank();
            assertThat(question.question()).isNotBlank();
            assertThat(CATEGORIES).contains(question.category());
            assertThat(question.expectedClauseIds()).doesNotHaveDuplicates().isSubsetOf(knownClauses);
            assertThat(question.expectedClauseIds().isEmpty()).isEqualTo(question.category().equals("no_answer"));
        }
    }

    private List<Match> keywordCandidates(String question) {
        String normalized = normalize(question);
        var queryBigrams = bigrams(normalized);
        if (queryBigrams.isEmpty()) {
            return List.of();
        }
        var families = Arrays.stream(PolicyCorpus.ProductFamily.values())
                .filter(family -> family.matches(normalized)).map(Enum::name).toList();
        // Use the same product filter and deterministic tie-break as the production search.
        return snapshot.documents().stream()
                .filter(document -> families.isEmpty() || families.contains(document.getMetadata().get("product")))
                .map(document -> {
                    double score = coverage(queryBigrams, bigrams(normalize(document.getText())));
                    return new Match(clauseId(document), score, document.getId());
                })
                .sorted(Comparator.comparingDouble(Match::score).reversed().thenComparing(Match::documentId))
                .limit(RESULT_LIMIT)
                .toList();
    }

    private static double chooseThreshold(List<KeywordRanking> calibration) {
        int noAnswer = (int) calibration.stream().filter(row -> row.question().expectedClauseIds().isEmpty()).count();
        int answerable = calibration.size() - noAnswer;
        return IntStream.rangeClosed(1, 20).mapToObj(step -> {
            double threshold = step / 20.0;
            int hits = 0;
            int abstentions = 0;
            for (KeywordRanking row : calibration) {
                var matches = atThreshold(row.matches(), threshold);
                if (row.question().expectedClauseIds().isEmpty()) {
                    abstentions += matches.isEmpty() ? 1 : 0;
                } else if (relevantRank(row.question(), matches) > 0) {
                    hits++;
                }
            }
            // Compare balanced accuracy as an integer; prefer the higher threshold when tied.
            return new Threshold(threshold, hits * noAnswer + abstentions * answerable);
        }).max(Comparator.comparingInt(Threshold::balancedNumerator).thenComparingDouble(Threshold::value))
                .orElseThrow().value();
    }

    private static List<Match> atThreshold(List<Match> matches, double threshold) {
        return matches.stream().filter(match -> match.score() >= threshold).toList();
    }

    private static Metrics summarize(List<Result> results, Function<Result, List<Match>> ranking) {
        int answerable = 0;
        int hitsAt1 = 0;
        int hitsAt2 = 0;
        int noAnswerReturned = 0;
        int multiClauseQuestions = 0;
        int allMultiClauseLabelsAt2 = 0;
        double reciprocalRanks = 0;
        double recallAt2 = 0;
        for (Result result : results) {
            var hits = ranking.apply(result);
            assertThat(hits).hasSizeLessThanOrEqualTo(RESULT_LIMIT);
            var expected = result.question().expectedClauseIds();
            if (expected.isEmpty()) {
                noAnswerReturned += hits.isEmpty() ? 0 : 1;
                continue;
            }
            answerable++;
            long relevant = hits.stream().map(Match::clauseId).filter(expected::contains).distinct().count();
            recallAt2 += (double) relevant / expected.size();
            if (expected.size() > 1) {
                multiClauseQuestions++;
                allMultiClauseLabelsAt2 += relevant == expected.size() ? 1 : 0;
            }
            int rank = relevantRank(result.question(), hits);
            if (rank > 0) {
                hitsAt1 += rank == 1 ? 1 : 0;
                hitsAt2++;
                reciprocalRanks += 1.0 / rank;
            }
        }
        return new Metrics(answerable, results.size() - answerable, hitsAt1, hitsAt2,
                noAnswerReturned, multiClauseQuestions, allMultiClauseLabelsAt2,
                recallAt2 / answerable, reciprocalRanks / answerable);
    }

    private static int relevantRank(Question question, List<Match> matches) {
        for (int index = 0; index < matches.size(); index++) {
            if (question.expectedClauseIds().contains(matches.get(index).clauseId())) {
                return index + 1;
            }
        }
        return 0;
    }

    private static String clauseId(Document document) {
        return document.getMetadata().get("clause").toString();
    }

    record Question(String id, String split, String category, String question, List<String> expectedClauseIds) {}

    record Match(String clauseId, double score, @JsonIgnore String documentId) {
        Match(String clauseId, double score) {
            this(clauseId, score, "");
        }
    }

    private record KeywordRanking(Question question, List<Match> matches) {}

    private record Threshold(double value, int balancedNumerator) {}

    record Result(Question question, List<Match> keyword, List<Match> hybrid) {}

    record Metrics(int answerable, int noAnswer, int hitsAt1, int hitsAt2, int noAnswerReturned,
                   int multiClauseQuestions, int allMultiClauseLabelsAt2, double recallAt2, double mrrAt2) {}

    record Report(String corpusRevision, int chunks, int rules, int totalQuestions, int calibrationQuestions,
                  double keywordThreshold, Metrics keyword, Metrics hybrid, List<Result> results) {}
}
