package com.kubemind.ai;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.retry.autoconfigure.SpringAiRetryAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Eval harness for the Explain prompt/model combo (KubeMind-AI-Plan.md §A4):
 * runs a fixture set of broken-resource snapshots (src/test/resources/eval/
 * scenarios.yaml) through the real redaction, system prompt and ChatClient, and
 * scores each answer by expected-keyword groups. This is what makes a prompt,
 * model or redaction change measurable instead of vibes: run it before and after.
 *
 * Deliberately NOT part of the normal build: it takes minutes and, with a hosted
 * provider, costs money — so it only runs when explicitly asked for.
 *
 *   cd backend && mvn test -Dtest=EvalHarness -Deval=true
 *
 * The model is chosen with the app's own KUBEMIND_AI_* / OLLAMA_* variables, from
 * the environment only: backend/.env is not read, so a key sitting there can't
 * turn a local run into a billed one.
 *
 * Options (system properties):
 *   -Deval.filter=oom       run only scenarios whose id contains the substring
 *   -Deval.minScore=0.8     fail the run if the pass ratio drops below this
 *
 * Not covered: the cluster briefing and runbook lookup Explain adds on top, which
 * depend on a database and would make two runs incomparable.
 */
class EvalHarness {

    /**
     * @param reject   terms that fail the answer if present: a wrong diagnosis can
     *                 still mention every expected word. May be null.
     * @param manifest for anything but a Pod: the object's YAML, which production
     *                 masks by structure rather than as text. May be null.
     */
    record Scenario(String id, List<String> expect, String reject, String manifest, String context) {

        /** What the context collectors would hand to the model. */
        String redacted() {
            String text = Redactor.redactText(context);
            return manifest == null ? text : ManifestCredentialMask.redactForReading(manifest) + "\n" + text;
        }
    }

    record ScenarioResult(String id, boolean passed, List<String> missedGroups, List<String> rejectedTerms, long durationMs, String sent, String answer) {}

    @Test
    @EnabledIfSystemProperty(named = "eval", matches = "true")
    void runEval() {
        // Same wiring as the app, so temperature, token limit and paths are the real ones.
        new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withConfiguration(AutoConfigurations.of(SpringAiRetryAutoConfiguration.class))
            .withUserConfiguration(AiModelFactory.class)
            .run(context -> {
                if (context.getStartupFailure() != null) throw context.getStartupFailure();
                AiProvider provider = AiProvider.from(context.getEnvironment());
                runEval(context.getBean(AiModelFactory.class).create(provider), provider);
            });
    }

    private void runEval(ChatClient client, AiProvider provider) throws Exception {
        String filter = System.getProperty("eval.filter", "");
        List<Scenario> scenarios = loadScenarios().stream().filter(s -> s.id().contains(filter)).toList();
        assertTrue(!scenarios.isEmpty(), "No scenarios matched filter '" + filter + "'");

        System.out.printf("%n=== KubeMind Eval · %s · model=%s · %d scenario(s) ===%n%n",
            provider.label(), provider.model(), scenarios.size());

        List<ScenarioResult> results = new ArrayList<>();
        long inputTokens = 0;
        long outputTokens = 0;
        for (Scenario s : scenarios) {
            String sent = s.redacted();
            long start = System.currentTimeMillis();
            ChatResponse response;
            try {
                response = client.prompt().user(sent).call().chatResponse();
            } catch (Exception e) {
                writeResults(provider, results); // the answers so far may have been paid for
                fail("Scenario '" + s.id() + "': " + AiFailure.of(e, provider).message() + " (" + AiFailure.forLog(e) + ")");
                return;
            }
            long durationMs = System.currentTimeMillis() - start;
            String answer = response == null || response.getResult() == null ? null : response.getResult().getOutput().getText();
            answer = answer == null ? "" : answer;
            Usage usage = response == null ? null : response.getMetadata().getUsage();
            if (usage != null) {
                inputTokens += usage.getPromptTokens() == null ? 0 : usage.getPromptTokens();
                outputTokens += usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens();
            }

            List<String> missed = missedGroups(s.expect(), answer);
            List<String> rejected = s.reject() == null ? List.of() : termsIn(s.reject(), answer);
            boolean passed = missed.isEmpty() && rejected.isEmpty();
            results.add(new ScenarioResult(s.id(), passed, missed, rejected, durationMs, sent, answer));
            System.out.printf("%-42s %s  (%.1fs)%s%n", s.id(), passed ? "PASS" : "FAIL", durationMs / 1000.0,
                (missed.isEmpty() ? "" : "  missed: " + missed) + (rejected.isEmpty() ? "" : "  wrongly says: " + rejected));
        }

        double score = score(results);
        System.out.printf("%n=== Score: %d/%d (%.0f%%) · tokens: %d in, %d out ===%n",
            results.stream().filter(ScenarioResult::passed).count(), results.size(), score * 100, inputTokens, outputTokens);
        writeResults(provider, results);

        String minScore = System.getProperty("eval.minScore", "");
        if (!minScore.isBlank()) {
            assertTrue(score >= Double.parseDouble(minScore),
                "Eval score %.2f is below the required minimum %s".formatted(score, minScore));
        }
    }

    private static List<String> missedGroups(List<String> expect, String answer) {
        return expect.stream().filter(group -> termsIn(group, answer).isEmpty()).toList();
    }

    /** Which of the pipe-separated terms the answer contains, ignoring case. */
    private static List<String> termsIn(String terms, String answer) {
        String lower = answer.toLowerCase(Locale.ROOT);
        return Arrays.stream(terms.split("\\|"))
            .map(term -> term.trim().toLowerCase(Locale.ROOT))
            .filter(lower::contains)
            .toList();
    }

    private static double score(List<ScenarioResult> results) {
        return results.isEmpty() ? 0 : (double) results.stream().filter(ScenarioResult::passed).count() / results.size();
    }

    private List<Scenario> loadScenarios() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/eval/scenarios.yaml")) {
            return new ObjectMapper(new YAMLFactory()).readValue(in, new TypeReference<>() {});
        }
    }

    /** One file per run, with what was sent and answered, so two runs can be diffed. */
    private static void writeResults(AiProvider provider, List<ScenarioResult> results) throws Exception {
        Path path = Path.of("target", "eval", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
            + "-" + provider.model().replaceAll("[^A-Za-z0-9.-]", "_") + ".json");
        Files.createDirectories(path.getParent());
        Files.writeString(path, new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(Map.of(
            "provider", provider.label(), "model", provider.model(), "score", score(results), "results", results)));
        System.out.println("Full results (with answers): " + path.toAbsolutePath());
    }
}
