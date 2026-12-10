package com.kubemind.ai;

import org.junit.jupiter.api.Test;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;

import static org.assertj.core.api.Assertions.assertThat;

class AiFailureTest {

    private static final AiProvider HOSTED =
        new AiProvider(AiProvider.Kind.ANTHROPIC, "some-model", "https://api.anthropic.com", "sk-x");
    private static final AiProvider LOCAL =
        new AiProvider(AiProvider.Kind.OLLAMA, "qwen2.5-coder:7b", "http://localhost:11434", "");

    @Test
    void tellsTheCommonFailuresApart() {
        assertThat(message(new NonTransientAiException("HTTP 429 - slow down"))).contains("rate limit");
        assertThat(message(new NonTransientAiException("HTTP 404 - nope"))).contains("some-model").contains("KUBEMIND_AI_MODEL");
        assertThat(message(new TransientAiException("HTTP 529 - overloaded"))).contains("having problems").contains("529");
        assertThat(message(new RuntimeException("wrapped", new InterruptedException()))).contains("took too long");
    }

    @Test
    void neverForwardsTheProvidersOwnText() {
        assertThat(message(new NonTransientAiException("HTTP 400 - your prompt said: pod payments-7f"))).doesNotContain("payments");
    }

    @Test
    void aNumberInsideTheTextIsNotAStatus() {
        assertThat(message(new NonTransientAiException("parsed 401 tokens"))).doesNotContain("API key");
    }

    @Test
    void ollamaKeepsItsOwnAdvice() {
        assertThat(AiFailure.of(new java.net.ConnectException("refused"), LOCAL).message()).contains("Is Ollama running?");
        assertThat(AiFailure.of(new NonTransientAiException("HTTP 404 - model not found"), LOCAL).message())
            .contains("ollama pull qwen2.5-coder:7b");
    }

    @Test
    void theLogLineIsRedactedAndShort() {
        String line = AiFailure.forLog(new NonTransientAiException("HTTP 400 - password=hunter2 " + "x y ".repeat(1_000)));

        assertThat(line).contains("HTTP 400").doesNotContain("hunter2");
        assertThat(line.length()).isLessThanOrEqualTo(501);
    }

    private static String message(Throwable cause) {
        return AiFailure.of(cause, HOSTED).message();
    }
}
