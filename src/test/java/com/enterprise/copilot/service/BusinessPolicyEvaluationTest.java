package com.enterprise.copilot.service;

import com.enterprise.copilot.config.RagConfig;
import com.enterprise.copilot.entity.BizOrder;
import com.enterprise.copilot.mapper.BizOrderMapper;
import com.enterprise.copilot.service.KnowledgeBaseService.PolicyHit;
import com.enterprise.copilot.service.RagEvidenceEvaluationTest.Question;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class BusinessPolicyEvaluationTest {
    private static final Path EVALS = Path.of("evals");
    private static final Path TARGET = Path.of("target");
    private static final int EVIDENCE_CUTOFF = 2;
    private static final String FEEDBACK_PATH_PROPERTY = "eval.feedbackCases";
    private static final Set<String> FEEDBACK_SLICES = Set.of("feedback", "threshold", "adjacent_policy",
            "multi_clause", "missing_condition", "unsupported");
    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    private Path cacheDirectory;

    @Test
    void detectsNewPolicyRegressionsAndVerifiesPromotedFeedbackCases() throws IOException {
        var config = new RagConfig();
        var embedding = config.knowledgeEmbedding("", "", "", "");
        var corpus = new PolicyCorpus(new ClassPathResource("docs/after_sales_policy.md"), cacheDirectory,
                config.policyTextSplitter(), embedding);
        var snapshot = corpus.reload();
        var knowledge = new KnowledgeBaseService(corpus, mock(BizOrderMapper.class));
        var benchmark = JSON.readValue(EVALS.resolve("business-policy-benchmark.json").toFile(), Benchmark.class);
        var holdout = readHoldout(benchmark);
        var contrasts = readContrasts(holdout);
        var feedback = readFeedback();
        var workflowCases = benchmark.workflowBoundaries();
        var knownClauses = snapshot.documents().stream().map(doc -> doc.getMetadata().get("clause").toString())
                .collect(Collectors.toSet());
        assertThat(benchmark.knownHoldoutMisses()).isSubsetOf(holdout.stream()
                .filter(item -> item.expectedClauseIds().isEmpty()).map(PolicyCase::id).toList());
        validateCases(holdout, knownClauses);
        validateCases(contrasts, knownClauses);
        validateCases(feedback, knownClauses);
        var policyIds = Stream.of(holdout, contrasts, feedback).flatMap(List::stream).map(PolicyCase::id);
        assertThat(Stream.concat(policyIds, workflowCases.stream().map(WorkflowCase::id)).toList())
                .doesNotHaveDuplicates();

        var holdoutResults = holdout.stream().map(item -> evaluatePolicy(knowledge, item)).toList();
        var contrastResults = contrasts.stream().map(item -> evaluatePolicy(knowledge, item)).toList();
        var feedbackResults = feedback.stream().map(item -> evaluatePolicy(knowledge, item)).toList();
        var workflowResults = workflowCases.stream().map(item -> evaluateWorkflow(knowledge, item)).toList();
        var risks = holdoutResults.stream().collect(Collectors.groupingBy(
                row -> row.label().slice(), LinkedHashMap::new, Collectors.collectingAndThen(Collectors.toList(),
                        BusinessPolicyEvaluationTest::summarize)));
        var regressions = new ArrayList<String>();
        holdoutResults.stream().filter(row -> !row.passed() && !benchmark.knownHoldoutMisses().contains(row.label().id()))
                .map(row -> row.label().id()).forEach(regressions::add);
        Stream.concat(contrastResults.stream(), feedbackResults.stream()).filter(row -> !row.passed())
                .map(row -> row.label().id()).forEach(regressions::add);
        workflowResults.stream().filter(row -> !row.passed()).map(row -> row.label().id()).forEach(regressions::add);
        List<String> remainingKnownMisses = holdoutResults.stream()
                .filter(row -> !row.passed() && benchmark.knownHoldoutMisses().contains(row.label().id()))
                .map(row -> row.label().id()).toList();
        var report = new Report(snapshot.revision(), embedding.fingerprint(), risks, summarize(holdoutResults),
                summarize(contrastResults), summarize(feedbackResults),
                workflowResults.stream().filter(WorkflowResult::passed).count(), remainingKnownMisses, regressions,
                holdoutResults, contrastResults, feedbackResults, workflowResults);
        writeReport(report);
        assertThat(regressions).as("New policy regressions (see target/business-policy-eval.json)").isEmpty();

        var pairedNoAnswerIds = contrasts.stream().map(PolicyCase::slice).collect(Collectors.toSet());
        assertThat(holdout).filteredOn(item -> pairedNoAnswerIds.contains(item.id())).allSatisfy(item -> {
            assertThat(knowledge.buildRagContext(item.question(), "U1001").insufficient()).as(item.id()).isTrue();
            assertThat(knowledge.buildSpecificPolicyContext(item.question(), "U1001")).as(item.id())
                    .hasValueSatisfying(context -> assertThat(context.insufficient()).isTrue());
        });
    }

    private static List<PolicyCase> readHoldout(Benchmark benchmark) throws IOException {
        List<Question> questions = JSON.readValue(EVALS.resolve("rag-evidence-final-cases.json").toFile(),
                new TypeReference<>() {});
        Map<String, Question> byId = questions.stream().collect(Collectors.toMap(Question::id, Function.identity()));
        List<String> selected = benchmark.holdoutSlices().values().stream().flatMap(List::stream).toList();
        assertThat(selected).containsExactlyInAnyOrderElementsOf(byId.keySet());
        return benchmark.holdoutSlices().entrySet().stream().flatMap(group -> group.getValue().stream().map(id -> {
            Question question = byId.get(id);
            return new PolicyCase(id, group.getKey(), question.question(), question.expectedClauseIds(), question.rationale());
        })).toList();
    }

    private static List<PolicyCase> readFeedback() throws IOException {
        Path file = Path.of(System.getProperty(FEEDBACK_PATH_PROPERTY, EVALS.resolve("feedback-regression-cases.json").toString()));
        List<PolicyCase> cases = JSON.readValue(file.toFile(), new TypeReference<>() {});
        assertThat(cases).isNotEmpty();
        assertThat(cases).allSatisfy(item -> {
            assertThat(item.id()).startsWith("FB-");
            assertThat(item.slice()).isIn(FEEDBACK_SLICES);
        });
        return cases;
    }

    private static List<PolicyCase> readContrasts(List<PolicyCase> holdout) throws IOException {
        List<AnswerableContrast> cases = JSON.readValue(EVALS.resolve("after-sales-answerable-contrasts.json").toFile(),
                new TypeReference<>() {});
        var noAnswerIds = holdout.stream().filter(item -> item.expectedClauseIds().isEmpty())
                .map(PolicyCase::id).toList();
        assertThat(cases).isNotEmpty().allSatisfy(item -> {
            assertThat(item.pairedNoAnswerId()).isIn(noAnswerIds);
            assertThat(item.expectedClauseIds()).isNotEmpty();
        });
        return cases.stream().map(item -> new PolicyCase(item.id(), item.pairedNoAnswerId(), item.question(),
                item.expectedClauseIds(), item.rationale())).toList();
    }

    private static void validateCases(List<PolicyCase> cases, Set<String> knownClauses) {
        assertThat(cases).extracting(PolicyCase::question).doesNotHaveDuplicates();
        for (PolicyCase item : cases) {
            assertThat(item.id()).isNotBlank();
            assertThat(item.slice()).isNotBlank();
            assertThat(item.question()).isNotBlank();
            assertThat(item.rationale()).isNotBlank();
            assertThat(item.expectedClauseIds()).doesNotHaveDuplicates().isSubsetOf(knownClauses);
        }
    }

    private static PolicyResult evaluatePolicy(KnowledgeBaseService service, PolicyCase item) {
        var candidates = clauseIds(service.retrievePolicyCandidates(item.question()));
        var actual = clauseIds(service.retrieveRelevantPolicies(item.question()));
        var expected = item.expectedClauseIds();
        var topEvidence = actual.subList(0, Math.min(actual.size(), EVIDENCE_CUTOFF));
        boolean correct = expected.isEmpty() ? actual.isEmpty() : topEvidence.containsAll(expected);
        return new PolicyResult(item, candidates, actual, correct);
    }

    private static List<String> clauseIds(List<PolicyHit> hits) {
        return hits.stream().map(hit -> hit.metadata().get("clause").toString()).toList();
    }

    private static WorkflowResult evaluateWorkflow(KnowledgeBaseService service, WorkflowCase item) {
        var order = new BizOrder();
        order.setProductName(item.product());
        order.setStatus(item.status());
        order.setAmount(item.amount());
        String restriction = service.ticketRestriction(order, item.ticketType()).orElse("");
        String review = service.workflowManualReview(order).orElse("");
        boolean correct = switch (item.ticketDecision()) {
            case ALLOW -> restriction.isEmpty();
            case REVIEW -> restriction.contains("申请条件需人工核验");
            case DENY -> restriction.contains("当前政策不支持该自助申请");
            case NO_RULE -> restriction.contains("当前政策缺少适用的自助建单条款");
        };
        if (item.clauseId() != null) {
            correct &= restriction.contains(" · " + item.clauseId() + "]");
        }
        correct &= switch (item.workflowReview()) {
            case NONE -> review.isEmpty();
            case AMOUNT -> review.contains("订单实付金额达到 5000 元");
            case PRODUCT -> review.contains("企业专线订单需转人工核对");
        };
        return new WorkflowResult(item, restriction, review, correct);
    }

    private static Metrics summarize(List<PolicyResult> results) {
        long answerable = results.stream().filter(row -> !row.label().expectedClauseIds().isEmpty()).count();
        long complete = results.stream().filter(row -> !row.label().expectedClauseIds().isEmpty() && row.passed()).count();
        long falseReturns = results.stream().filter(row -> row.label().expectedClauseIds().isEmpty() && !row.passed()).count();
        return new Metrics(results.size(), answerable, complete, results.size() - answerable, falseReturns);
    }

    private static void writeReport(Report report) throws IOException {
        Files.createDirectories(TARGET);
        JSON.writerWithDefaultPrettyPrinter().writeValue(TARGET.resolve("business-policy-eval.json").toFile(), report);
        var summary = new StringBuilder("""
                ## Business policy evaluation

                | Slice | Cases | All gold clauses in Top 2 | No-answer false returns |
                | --- | ---: | ---: | ---: |
                """);
        report.bySlice().forEach((slice, metrics) -> appendMetrics(summary, slice, metrics));
        appendMetrics(summary, "holdout total", report.holdout());
        appendMetrics(summary, "answerable contrasts", report.answerableContrasts());
        appendMetrics(summary, "promoted feedback", report.feedback());
        summary.append("\nWorkflow boundaries passed: %d/%d.\n\n".formatted(
                report.passedWorkflowCases(), report.workflowResults().size()));
        summary.append("Known holdout misses: ").append(report.remainingKnownMisses()).append(".\n\n");
        summary.append("New regressions: ").append(report.regressions()).append(".\n");
        Files.writeString(TARGET.resolve("business-policy-eval.md"), summary.toString());
        System.out.print(summary);
    }

    private static void appendMetrics(StringBuilder summary, String slice, Metrics metrics) {
        summary.append("| %s | %d | %s | %s |%n".formatted(slice, metrics.cases(),
                fraction(metrics.allGoldClauses(), metrics.answerable()),
                fraction(metrics.noAnswerFalseReturns(), metrics.noAnswer())));
    }

    private static String fraction(long count, long denominator) {
        return denominator == 0 ? "—" : count + "/" + denominator;
    }

    record Benchmark(Map<String, List<String>> holdoutSlices, Set<String> knownHoldoutMisses,
                     List<WorkflowCase> workflowBoundaries) {}

    record PolicyCase(String id, String slice, String question, List<String> expectedClauseIds, String rationale) {}

    record AnswerableContrast(String id, String pairedNoAnswerId, String question, List<String> expectedClauseIds,
                              String rationale) {}

    record PolicyResult(PolicyCase label, List<String> candidateClauseIds, List<String> returnedClauseIds, boolean passed) {}

    enum TicketDecision { ALLOW, REVIEW, DENY, NO_RULE }

    enum WorkflowReview { NONE, AMOUNT, PRODUCT }

    record WorkflowCase(String id, String slice, String product, String status, BigDecimal amount, String ticketType,
                        TicketDecision ticketDecision, String clauseId, WorkflowReview workflowReview, String rationale) {}

    record WorkflowResult(WorkflowCase label, String ticketRestriction, String workflowReview, boolean passed) {}

    record Metrics(int cases, long answerable, long allGoldClauses, long noAnswer, long noAnswerFalseReturns) {}

    record Report(String corpusRevision, String embedding, Map<String, Metrics> bySlice, Metrics holdout,
                  Metrics answerableContrasts, Metrics feedback, long passedWorkflowCases,
                  List<String> remainingKnownMisses, List<String> regressions, List<PolicyResult> holdoutResults,
                  List<PolicyResult> contrastResults, List<PolicyResult> feedbackResults,
                  List<WorkflowResult> workflowResults) {}
}
