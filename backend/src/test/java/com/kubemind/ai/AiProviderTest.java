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
        for (String url : new String[] {"openrouter.ai/api/v1", "file:///etc/passwd", "https://user:hunter2@proxy/v1",
            "https://proxy/v1?key=hunter2"}) {
            assertThatThrownBy(() -> resolve("provider", "openai", "model", "m", "api-key", KEY, "base-url", url))
                .hasMessageContaining("KUBEMIND_AI_BASE_URL").hasMessageNotContaining("hunter2");
        }
    }

    @Test
    void knowsWhetherRequestsLeaveThePrivateNetwork() {
        for (String inside : new String[] {"http://localhost:11434", "http://127.0.0.1:1", "http://ollama:11434",
            "http://10.2.3.4", "http://172.20.0.5", "http://192.168.1.9", "http://[::1]:11434",
            "http://vllm.ai.svc:8000", "http://vllm.ai.svc.cluster.local", "http://host.docker.internal:11434"}) {
            assertThat(at(inside).external()).as(inside).isFalse();
        }
        for (String outside : new String[] {"https://api.anthropic.com", "https://openrouter.ai/api/v1",
            "http://172.32.0.1", "http://10.evil.com", "http://localhost.evil.com", "http://[2001:db8::1]", "not a url", ""}) {
            assertThat(at(outside).external()).as(outside).isTrue();
        }
    }

    /** Ollama on purpose: the provider's name must not be what decides. */
    private static AiProvider at(String baseUrl) {
        return new AiProvider(AiProvider.Kind.OLLAMA, "m", baseUrl, "");
    }

    @Test
    void infoForTheUiCarriesNoKey() throws Exception {
        var models = org.mockito.Mockito.mock(AiModels.class);
        org.mockito.Mockito.when(models.describe())
            .thenReturn(resolve("provider", "anthropic", "model", "m", "api-key", KEY));
        var info = new AiInfoController(models).info();

        assertThat(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(info)).isEqualTo(
            "{\"provider\":\"Anthropic\",\"model\":\"m\",\"host\":\"api.anthropic.com\",\"external\":true}");
    }

    @Test
    void neverPrintsTheKey() {
        assertThat(resolve("provider", "openai", "model", "m", "api-key", KEY).toString()).doesNotContain(KEY);
    }
}
