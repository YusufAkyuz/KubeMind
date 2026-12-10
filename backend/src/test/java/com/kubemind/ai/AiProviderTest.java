package com.kubemind.ai;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AiProviderTest {

    private static final String KEY = "sk-test-do-not-print";

    /** Alternating key/value under kubemind.ai. */
    private static AiProvider resolve(String... settings) {
        var env = new MockEnvironment()
            .withProperty("spring.ai.ollama.base-url", "http://localhost:11434")
            .withProperty("spring.ai.ollama.chat.options.model", "qwen2.5-coder:7b");
        for (int i = 0; i < settings.length; i += 2) env.setProperty("kubemind.ai." + settings[i], settings[i + 1]);
        return AiProvider.from(env);
    }

    @Test
    void staysOnOllamaUnlessToldOtherwise() {
        // "" is what docker compose passes for a variable nobody set.
        for (AiProvider provider : new AiProvider[] {resolve(), resolve("provider", "")}) {
            assertThat(provider.kind()).isEqualTo(AiProvider.Kind.OLLAMA);
            assertThat(provider.model()).isEqualTo("qwen2.5-coder:7b");
        }
    }

    @Test
    void aHostedProviderNeedsAKeyAndAModel() {
        assertThatThrownBy(() -> resolve("provider", "anthropic", "model", "m"))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("KUBEMIND_AI_API_KEY");
        assertThatThrownBy(() -> resolve("provider", "openai", "api-key", KEY))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("KUBEMIND_AI_MODEL")
            .hasMessageNotContaining(KEY);
    }

    @Test
    void aSelfHostedCompatibleServerMayHaveNoKey() {
        AiProvider provider = resolve("provider", "openai", "model", "m", "base-url", "http://vllm.ai.svc:8000/v1/");

        assertThat(provider.apiKey()).isEmpty();
        assertThat(provider.baseUrl()).isEqualTo("http://vllm.ai.svc:8000/v1");
        // Saying "OpenAI" here would tell people their data goes somewhere it doesn't.
        assertThat(provider.label()).isEqualTo("vllm.ai.svc");
    }

    @Test
    void namesTheChoicesWhenTheProviderIsUnknown() {
        assertThatThrownBy(() -> resolve("provider", "claude"))
            .hasMessageContaining("'claude'").hasMessageContaining("ollama, openai, anthropic");
    }

    @Test
    void refusesAnUnusableBaseUrlWithoutRepeatingIt() {
        for (String url : new String[] {"openrouter.ai/api/v1", "file:///etc/passwd", "https://user:hunter2@proxy/v1"}) {
            assertThatThrownBy(() -> resolve("provider", "openai", "model", "m", "api-key", KEY, "base-url", url))
                .hasMessageContaining("KUBEMIND_AI_BASE_URL").hasMessageNotContaining("hunter2");
        }
    }

    @Test
    void neverPrintsTheKey() {
        assertThat(resolve("provider", "openai", "model", "m", "api-key", KEY).toString()).doesNotContain(KEY);
    }
}
