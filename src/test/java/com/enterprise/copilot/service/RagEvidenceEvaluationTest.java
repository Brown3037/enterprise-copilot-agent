package com.enterprise.copilot.service;

import com.enterprise.copilot.config.RagConfig;
import com.enterprise.copilot.mapper.BizOrderMapper;
import com.enterprise.copilot.service.KnowledgeBaseService.PolicyHit;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class RagEvidenceEvaluationTest {

    private static final int RESULT_LIMIT = 2;
    private static final List<String> CATEGORIES = List.of("answerable", "near_no_answer", "unrelated_no_answer");

    @TempDir
    private Path cacheDirectory;

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "development, rag-evidence-development-cases.json, rag-evidence-development-eval.json, 36, 18, 15, 15",
            "validation, rag-evidence-validation-cases.json, rag-evidence-validation-eval.json, 30, 15, 15, 15",
            "holdout, rag-evidence-final-cases.json, rag-evidence-eval.json, 24, 12, 11, 12"
    })
    void comparesHybridRetrievalBeforeAndAfterTheEvidenceGate(String suite, String input, String output,
                                                              int size, int answerable,
                                                              int minimumHitAt1, int minimumHitAt2) throws IOException {
        requireQuality(evaluateSuite(suite, input, output, size, answerable), minimumHitAt1, minimumHitAt2);
    }

    @Test
    void reportsBlindDataset() throws IOException {
        var report = evaluateSuite("blind", "rag-evidence-blind-cases.json", "rag-evidence-blind-eval.json", 24, 12);
        requireQuality(report, 10, 12);
        requireCompleteEvidence(report);
    }

    @Test
    void guardsIndependentBlindRetestAgainstRegressions() throws IOException {
        var report = evaluateSuite("blind_retest", "rag-evidence-blind-retest-cases.json",
                "rag-evidence-blind-retest-eval.json", 30, 15);
        requireQuality(report, 15, 15);
        requireCompleteEvidence(report);
    }

    @Test
    void guardsThirdBlindDatasetAgainstRegressions() throws IOException {
        var report = evaluateSuite("blind_round3", "rag-evidence-blind-round3-cases.json",
                "rag-evidence-blind-round3-eval.json", 30, 15);
        requireQuality(report, 15, 15);
        requireCompleteEvidence(report);
    }

    @Test
    void guardsFourthBlindDatasetAgainstRegressions() throws IOException {
        var report = evaluateSuite("blind_round4", "rag-evidence-blind-round4-cases.json",
                "rag-evidence-blind-round4-eval.json", 36, 18);
        requireQuality(report, 17, 18);
        requireCompleteEvidence(report);
    }

    @Test
    void guardsFifthBlindDatasetAgainstRegressions() throws IOException {
        var report = evaluateSuite("blind_round5", "rag-evidence-blind-round5-cases.json",
                "rag-evidence-blind-round5-eval.json", 36, 18);
        requireQuality(report, 18, 18);
        requireCompleteEvidence(report);
    }

    @Test
    void guardsSixthBlindDatasetAgainstRegressions() throws IOException {
        var report = evaluateSuite("blind_round6", "rag-evidence-blind-round6-cases.json",
                "rag-evidence-blind-round6-eval.json", 36, 18);
        requireQuality(report, 18, 18);
        requireCompleteEvidence(report);
    }

    @Test
    void guardsSeventhBlindDatasetAgainstRegressions() throws IOException {
        var report = evaluateSuite("blind_round7", "rag-evidence-blind-round7-cases.json",
                "rag-evidence-blind-round7-eval.json", 36, 18);
        requireQuality(report, 18, 18);
        requireCompleteEvidence(report);
    }

    @Test
    void guardsEighthBlindDatasetAgainstRegressions() throws IOException {
        var report = evaluateSuite("blind_round8", "rag-evidence-blind-round8-cases.json",
                "rag-evidence-blind-round8-eval.json", 36, 18);
        requireQuality(report, 18, 18);
        requireCompleteEvidence(report);
    }

    @Test
    void reportsNinthBlindDataset() throws IOException {
        evaluateSuite("blind_round9", "rag-evidence-blind-round9-cases.json",
                "rag-evidence-blind-round9-eval.json", 36, 18);
    }

    private static void requireCompleteEvidence(Report report) {
        var missingEvidence = report.results().stream()
                .filter(row -> !coversGoldClauses(row.afterGate(), row.question().expectedClauseIds()))
                .map(row -> row.question().id()).toList();
        assertThat(missingEvidence).as("Incomplete evidence in %s", report.suite()).isEmpty();
    }

    private static void requireQuality(Report report, int minimumHitAt1, int minimumHitAt2) {
        var falseReturns = report.results().stream()
                .filter(row -> row.question().expectedClauseIds().isEmpty() && !row.afterGate().isEmpty())
                .map(row -> row.question().id()).toList();
        assertThat(falseReturns).as("False returns in %s", report.suite()).isEmpty();
        assertThat(report.overall().afterGate().hitAt1()).as("%s Hit@1", report.suite()).isGreaterThanOrEqualTo(minimumHitAt1);
        assertThat(report.overall().afterGate().hitAt2()).as("%s Hit@2", report.suite()).isGreaterThanOrEqualTo(minimumHitAt2);
    }

    private Report evaluateSuite(String suite, String input, String output, int size, int answerable) throws IOException {
        var config = new RagConfig();
        var embedding = config.knowledgeEmbedding("", "", "", "");
        var corpus = new PolicyCorpus(new ClassPathResource("docs/after_sales_policy.md"), cacheDirectory,
                config.policyTextSplitter(), embedding);
        var snapshot = corpus.reload();
        var knowledge = new KnowledgeBaseService(corpus, mock(BizOrderMapper.class));
        var json = new ObjectMapper();
        List<Question> questions = json.readValue(Path.of("evals", input).toFile(), new TypeReference<>() {});
        validateLabels(questions, snapshot, size, answerable);

        var results = questions.stream().map(question -> evaluate(knowledge, question)).toList();
        Map<String, Comparison> byCategory = new LinkedHashMap<>();
        for (String category : CATEGORIES) {
            var group = results.stream().filter(row -> row.question().category().equals(category)).toList();
            byCategory.put(category, compare(group));
        }

        var overall = compare(results);
        var report = new Report(suite, snapshot.revision(), embedding.fingerprint(), snapshot.documents().size(),
                results.size(), overall, byCategory, results);
        Path reportFile = Path.of("target", output);
        Files.createDirectories(reportFile.getParent());
        json.writerWithDefaultPrettyPrinter().writeValue(reportFile.toFile(), report);
        System.out.printf("RAG evidence %s: before=%s; after=%s; declined by gate=%d%n",
                suite, overall.beforeGate(), overall.afterGate(), overall.declinedByGate());
        return report;
    }

    private static Result evaluate(KnowledgeBaseService knowledge, Question question) {
        var beforeGate = knowledge.retrievePolicyCandidates(question.question());
        var afterGate = knowledge.retrieveRelevantPolicies(question.question());
        assertThat(beforeGate).as("baseline Top %d for %s", RESULT_LIMIT, question.id())
                .hasSizeLessThanOrEqualTo(RESULT_LIMIT);
        if (!afterGate.isEmpty()) {
            assertThat(afterGate).as("a passed gate must preserve ranked evidence for %s", question.id())
                    .containsExactlyElementsOf(beforeGate);
        }
        return new Result(question, beforeGate.stream().map(RagEvidenceEvaluationTest::match).toList(),
                afterGate.stream().map(RagEvidenceEvaluationTest::match).toList(),
                !beforeGate.isEmpty() && afterGate.isEmpty());
    }

    private static void validateLabels(List<Question> questions, PolicyCorpus.Snapshot snapshot, int size, int answerable) {
        var knownClauses = snapshot.documents().stream()
                .map(document -> document.getMetadata().get("clause").toString()).distinct().toList();
        assertThat(questions).hasSize(size);
        assertThat(questions).extracting(Question::id).doesNotHaveDuplicates();
        assertThat(questions).extracting(Question::question).doesNotHaveDuplicates();
        assertThat(questions.stream().map(Question::category).distinct().toList())
                .containsExactlyInAnyOrderElementsOf(CATEGORIES);
        assertThat(questions).filteredOn(question -> question.category().equals("answerable")).hasSize(answerable);
        for (Question question : questions) {
            assertThat(question.id()).isNotBlank();
            assertThat(question.question()).isNotBlank();
            assertThat(question.rationale()).isNotBlank();
            assertThat(question.expectedClauseIds()).as("gold clause IDs for %s", question.id())
                    .doesNotHaveDuplicates().isSubsetOf(knownClauses);
            assertThat(question.expectedClauseIds().isEmpty()).as("answerability for %s", question.id())
                    .isEqualTo(!question.category().equals("answerable"));
        }
    }

    private static Match match(PolicyHit hit) {
        return new Match(hit.metadata().get("clause").toString(), hit.score());
    }

    private static Comparison compare(List<Result> results) {
        long declined = results.stream().filter(Result::declinedByGate).count();
        return new Comparison(summarize(results, Result::beforeGate), summarize(results, Result::afterGate), declined);
    }

    private static Metrics summarize(List<Result> results, Function<Result, List<Match>> retrieval) {
        int answerable = 0;
        int hitAt1 = 0;
        int hitAt2 = 0;
        int completeAt2 = 0;
        int noAnswerFalseReturns = 0;
        for (Result result : results) {
            var expected = result.question().expectedClauseIds();
            var matches = retrieval.apply(result);
            if (expected.isEmpty()) {
                noAnswerFalseReturns += matches.isEmpty() ? 0 : 1;
            } else {
                answerable++;
                hitAt1 += !matches.isEmpty() && expected.contains(matches.getFirst().clauseId()) ? 1 : 0;
                hitAt2 += matches.stream().anyMatch(hit -> expected.contains(hit.clauseId())) ? 1 : 0;
                completeAt2 += coversGoldClauses(matches, expected) ? 1 : 0;
            }
        }
        return new Metrics(answerable, results.size() - answerable, hitAt1, hitAt2, completeAt2, noAnswerFalseReturns);
    }

    private static boolean coversGoldClauses(List<Match> matches, List<String> expected) {
        return matches.stream().map(Match::clauseId).toList().containsAll(expected);
    }

    record Question(String id, String category, String question, List<String> expectedClauseIds, String rationale) {}

    record Match(String clauseId, double score) {}

    record Result(Question question, List<Match> beforeGate, List<Match> afterGate, boolean declinedByGate) {}

    record Metrics(int answerable, int noAnswer, int hitAt1, int hitAt2, int completeAt2, int noAnswerFalseReturns) {}

    record Comparison(Metrics beforeGate, Metrics afterGate, long declinedByGate) {}

    record Report(String suite, String corpusRevision, String embedding, int chunks, int totalQuestions, Comparison overall,
                  Map<String, Comparison> byCategory, List<Result> results) {}
}
