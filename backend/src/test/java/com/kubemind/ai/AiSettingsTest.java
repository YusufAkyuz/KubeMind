package com.kubemind.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kubemind.audit.AuditService;
import com.kubemind.cluster.CryptoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.http.HttpStatus;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** {@link AiSettingsService} and {@link AiModels} together: what is saved, and what then answers. */
class AiSettingsTest {

    private static final String KEY = "sk-do-not-leak";
    private static final String ENCRYPTION_KEY = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=";
    private static final String OTHER_ENCRYPTION_KEY = "HxwdHBsaGRgXFhUUExIREA8ODQwLCgkIBwYFBAMCAQA=";

    /** In-memory stand-in for the one-row table, shared by "restarts" within a test. */
    private final AtomicReference<AiSettings> row = new AtomicReference<>();
    private AiModelFactory factory;
    private AuditService audit;
    private AiModels models;
    private AiSettingsService service;

    @BeforeEach
    void setUp() {
        start(ENCRYPTION_KEY);
    }

    private void start(String encryptionKey, String... environment) {
        var repository = mock(AiSettingsRepository.class);
        when(repository.findById(AiSettings.ID)).thenAnswer(inv -> Optional.ofNullable(row.get()));
        when(repository.save(any())).thenAnswer(inv -> {
            row.set(inv.getArgument(0));
            return inv.getArgument(0);
        });
        factory = mock(AiModelFactory.class);
        when(factory.create(any())).thenAnswer(inv -> mock(ChatClient.class, RETURNS_DEEP_STUBS));
        audit = mock(AuditService.class);
        var env = new MockEnvironment()
            .withProperty("spring.ai.ollama.base-url", "http://localhost:11434")
            .withProperty("spring.ai.ollama.chat.options.model", "qwen");
        for (int i = 0; i < environment.length; i += 2) env.setProperty("kubemind.ai." + environment[i], environment[i + 1]);
        var crypto = new CryptoService(encryptionKey);
        models = new AiModels(repository, crypto, factory, env);
        service = new AiSettingsService(repository, models, factory, crypto, audit);
    }

    private static AiSettingsService.Draft draft(String provider, String model, String baseUrl, String key) {
        return new AiSettingsService.Draft(provider, model, baseUrl, key, null);
    }

    private static void assertRefused(Runnable action, HttpStatus status, String message) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ResponseStatusException.class, e -> {
            assertThat(e.getStatusCode()).isEqualTo(status);
            assertThat(e.getReason()).contains(message).doesNotContain(KEY);
        });
    }

    @Test
    void ollamaAnswersUntilSomethingIsSaved() {
        assertThat(models.current().provider())
            .isEqualTo(new AiProvider(AiProvider.Kind.OLLAMA, "qwen", "http://localhost:11434", ""));
        assertThat(service.view().editable()).isTrue();
    }

    @Test
    void aSavedProviderAnswersTheNextRequestWithoutARestart() {
        var before = models.current();
        service.save("root", draft("anthropic", "some-model", "", KEY));

        var after = models.current();

        assertThat(after.provider()).isEqualTo(
            new AiProvider(AiProvider.Kind.ANTHROPIC, "some-model", "https://api.anthropic.com", KEY));
        assertThat(after.client()).isNotSameAs(before.client());
        assertThat(models.current()).isSameAs(after); // not rebuilt per request
        verify(factory, times(2)).create(any());
    }

    @Test
    void theKeyIsStoredEncryptedAndNeverComesBack() throws Exception {
        var view = service.save("root", draft("openai", "m", "", KEY));

        assertThat(row.get().getApiKeyEncrypted()).isNotBlank().doesNotContain(KEY);
        assertThat(view.apiKeySet()).isTrue();
        assertThat(new ObjectMapper().findAndRegisterModules().writeValueAsString(view)).doesNotContain(KEY);
        assertThat(draft("openai", "m", "", KEY).toString()).doesNotContain(KEY);
        assertThat(models.describe().apiKey()).isEmpty();

        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.captor();
        verify(audit).record(eq("root"), isNull(), eq("UPDATE_AI_SETTINGS"), anyString(), payload.capture(), eq(true), isNull());
        assertThat(payload.getValue()).containsEntry("apiKey", "replaced").containsEntry("host", "api.openai.com");
        assertThat(payload.getValue().toString()).doesNotContain(KEY);
    }

    @Test
    void aBlankKeyKeepsTheSavedOneForTheSameAddress() {
        service.save("root", draft("openai", "m", "", KEY));
        // Spelled out, but the same place as the default.
        service.save("root", draft("openai", "other-model", "https://api.openai.com/", ""));

        assertThat(models.current().provider().apiKey()).isEqualTo(KEY);
        assertThat(models.current().provider().model()).isEqualTo("other-model");
    }

    /** Otherwise: change the address to a server of your own, press test, read the key from its log. */
    @Test
    void theSavedKeyIsNeverSentToAnotherAddress() {
        service.save("root", draft("openai", "m", "", KEY));

        assertRefused(() -> service.test(draft("anthropic", "m", "https://evil.example", "")),
            HttpStatus.BAD_REQUEST, "isn't sent elsewhere");

        service.test(draft("openai", "m", "https://evil.example/v1", ""));
        service.save("root", draft("openai", "m", "https://evil.example/v1", ""));
        assertThat(models.current().provider().apiKey()).isEmpty();
        assertThat(row.get().getApiKeyEncrypted()).isNull();

        ArgumentCaptor<AiProvider> built = ArgumentCaptor.captor();
        verify(factory, times(2)).create(built.capture());
        assertThat(built.getAllValues()).allSatisfy(p -> assertThat(p.apiKey()).isEmpty());
    }

    @Test
    void theEnvironmentWinsOverWhatWasSaved() {
        service.save("root", draft("anthropic", "m", "", KEY));

        start(ENCRYPTION_KEY, "provider", "ollama"); // "nothing leaves this network", whatever anyone clicks

        assertThat(models.current().provider().kind()).isEqualTo(AiProvider.Kind.OLLAMA);
        assertThat(service.view().editable()).isFalse();
        assertRefused(() -> service.save("root", draft("anthropic", "m", "", KEY)), HttpStatus.CONFLICT, "KUBEMIND_AI_PROVIDER");
        assertRefused(() -> service.test(draft("anthropic", "m", "", KEY)), HttpStatus.CONFLICT, "KUBEMIND_AI_PROVIDER");
        verify(factory, times(1)).create(any()); // only current() above
    }

    @Test
    void refusesWhatCannotWork() {
        assertRefused(() -> service.save("root", draft("gemini", "m", "", KEY)), HttpStatus.BAD_REQUEST, "Choose a provider");
        assertRefused(() -> service.save("root", draft("openai", "", "", KEY)), HttpStatus.BAD_REQUEST, "model");
        assertRefused(() -> service.save("root", draft("openai", "m", "", "")), HttpStatus.BAD_REQUEST, "Enter an API key");
        assertRefused(() -> service.save("root", draft("openai", "m", "", KEY + "\nX-Evil: 1")), HttpStatus.BAD_REQUEST, "API key");
        assertRefused(() -> service.save("root", draft("openai", "m", "http://u:p@host", KEY)), HttpStatus.BAD_REQUEST, "address");
        assertRefused(() -> service.test(draft("openai", "m", "http://169.254.169.254/latest", "")),
            HttpStatus.BAD_REQUEST, "not allowed");

        assertThat(row.get()).isNull();
        verify(factory, never()).create(any());
        verify(audit, times(5)).record(eq("root"), isNull(), eq("UPDATE_AI_SETTINGS"), anyString(), any(), eq(false), anyString());
    }

    @Test
    void withoutAnEncryptionKeyOnlyKeylessServersCanBeSaved() {
        start("");

        assertRefused(() -> service.save("root", draft("openai", "m", "", KEY)),
            HttpStatus.SERVICE_UNAVAILABLE, "KUBEMIND_ENCRYPTION_KEY");
        assertThat(row.get()).isNull();

        service.save("root", draft("openai", "m", "http://vllm.ai.svc:8000/v1", ""));
        assertThat(models.current().provider().label()).isEqualTo("vllm.ai.svc");
    }

    /** The page that fixes it has to keep working. */
    @Test
    void anUnreadableKeyIsExplainedAndCanBeReplaced() {
        service.save("root", draft("openai", "m", "", KEY));
        start(OTHER_ENCRYPTION_KEY);

        assertRefused(() -> models.current(), HttpStatus.SERVICE_UNAVAILABLE, "enter the key again");
        assertThat(models.describe().label()).isEqualTo("OpenAI");
        assertThat(service.view().provider()).isEqualTo("openai");

        assertRefused(() -> service.save("root", draft("openai", "m", "", "")),
            HttpStatus.SERVICE_UNAVAILABLE, "enter the key again");
        service.save("root", draft("openai", "m", "", KEY));
        assertThat(models.current().provider().apiKey()).isEqualTo(KEY);
    }

    @Test
    void backgroundSummariesFollowTheModelUnlessDecided() {
        assertThat(models.backgroundSummaries()).isTrue();

        service.save("root", draft("anthropic", "m", "", KEY));
        assertThat(models.backgroundSummaries()).isFalse();

        service.save("root", new AiSettingsService.Draft("anthropic", "m", "", "", true));
        assertThat(models.backgroundSummaries()).isTrue();

        start(ENCRYPTION_KEY, "background-summaries", "false");
        assertThat(models.backgroundSummaries()).isFalse();
        assertThat(service.view().backgroundSummariesEditable()).isFalse();
        assertThat(service.view().backgroundSummaries()).isFalse();

        assertThatThrownBy(() -> start(ENCRYPTION_KEY, "background-summaries", "flase"))
            .hasMessageContaining("KUBEMIND_AI_BACKGROUND_SUMMARIES");
    }

    @Test
    void theTestReportsTheOutcomeButNotTheAnswer() {
        var client = mock(ChatClient.class, RETURNS_DEEP_STUBS);
        when(factory.create(any())).thenReturn(client);

        when(client.prompt().user(anyString()).stream().content()).thenReturn(Flux.just("internal ", "page"));
        var ok = service.test(draft("openai", "m", "", KEY));
        assertThat(ok.ok()).isTrue();
        assertThat(ok.message()).contains("OpenAI").doesNotContain("internal");

        when(client.prompt().user(anyString()).stream().content()).thenReturn(Flux.empty());
        assertThat(service.test(draft("openai", "m", "", KEY)).ok()).isFalse();

        when(client.prompt().user(anyString()).stream().content())
            .thenReturn(Flux.error(new org.springframework.ai.retry.NonTransientAiException("HTTP 401 - bad key " + KEY)));
        var refused = service.test(draft("openai", "m", "", KEY));
        assertThat(refused.ok()).isFalse();
        assertThat(refused.message()).contains("refused the API key").doesNotContain(KEY);

        assertThat(row.get()).isNull(); // testing saves nothing
    }
}
