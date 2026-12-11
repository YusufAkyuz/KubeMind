package com.kubemind.ai;

import com.kubemind.audit.AuditService;
import com.kubemind.cluster.CryptoService;
import com.kubemind.common.CloudMetadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * An admin's choice of model. The API key goes in and never comes out: the view
 * only says whether there is one, and it stays tied to the address it was
 * entered for — otherwise pointing the address at another server and pressing
 * "test" would be a way to read it.
 */
@Service
public class AiSettingsService {

    private static final Logger log = LoggerFactory.getLogger(AiSettingsService.class);

    /** Generous, because a local model may have to be loaded into memory first. */
    private static final Duration TEST_TIMEOUT = Duration.ofSeconds(60);
    private static final int MAX_MODEL = 128;
    private static final int MAX_URL = 512;
    private static final int MAX_KEY = 1024;
    /** It becomes an HTTP header. Anything else is a paste accident, which the HTTP client would quote in its error. */
    private static final Pattern PRINTABLE = Pattern.compile("[\\x21-\\x7e]+");

    private final AiSettingsRepository repository;
    private final AiModels models;
    private final AiModelFactory factory;
    private final CryptoService crypto;
    private final AuditService auditService;

    public AiSettingsService(AiSettingsRepository repository, AiModels models, AiModelFactory factory,
                             CryptoService crypto, AuditService auditService) {
        this.repository = repository;
        this.models = models;
        this.factory = factory;
        this.crypto = crypto;
        this.auditService = auditService;
    }

    /**
     * @param editable                    false while KUBEMIND_AI_PROVIDER decides
     * @param canStoreKey                 false without KUBEMIND_ENCRYPTION_KEY
     * @param model                       blank: the provider's default
     * @param baseUrl                     blank: the provider's default
     * @param backgroundSummaries         null: automatic
     * @param backgroundSummariesEditable false while KUBEMIND_AI_BACKGROUND_SUMMARIES decides
     * @param ollamaModel                 what a blank model means for Ollama
     * @param ollamaBaseUrl               what a blank address means for Ollama
     */
    public record View(boolean editable, boolean canStoreKey, String provider, String model, String baseUrl,
                       boolean apiKeySet, Boolean backgroundSummaries, boolean backgroundSummariesEditable,
                       String ollamaModel, String ollamaBaseUrl, String updatedBy, Instant updatedAt) {}

    /** @param apiKey blank keeps the saved one, provided it is for the same provider and address */
    public record Draft(String provider, String model, String baseUrl, String apiKey, Boolean backgroundSummaries) {

        /** A record's generated toString would print the key into whatever logs the request. */
        @Override
        public String toString() {
            return "Draft[provider=" + provider + ", model=" + model + "]";
        }
    }

    public record TestResult(boolean ok, String message) {}

    public View view() {
        Boolean summaries = models.environmentSummaries().orElse(null);
        if (models.setByEnvironment()) {
            AiProvider provider = models.startupProvider();
            return new View(false, crypto.isAvailable(), nameOf(provider.kind()), provider.model(), provider.baseUrl(),
                !provider.apiKey().isEmpty(), summaries, false, "", "", null, null);
        }
        boolean summariesEditable = summaries == null;
        AiProvider ollama = models.startupProvider();
        return repository.findById(AiSettings.ID)
            .map(s -> new View(true, crypto.isAvailable(), nameOf(s.getKind()), s.getModel(), s.getBaseUrl(),
                s.getApiKeyEncrypted() != null, summariesEditable ? s.getBackgroundSummaries() : summaries,
                summariesEditable, ollama.model(), ollama.baseUrl(), s.getUpdatedBy(), s.getUpdatedAt()))
            .orElseGet(() -> new View(true, crypto.isAvailable(), nameOf(AiProvider.Kind.OLLAMA), "", "",
                false, summaries, summariesEditable, ollama.model(), ollama.baseUrl(), null, null));
    }

    public View save(String username, Draft draft) {
        Map<String, Object> payload = new HashMap<>();
        try {
            requireEditable();
            Checked checked = check(draft);
            AiProvider described = models.resolve(checked.kind(), checked.model(), checked.baseUrl(), "");
            payload.put("provider", nameOf(checked.kind()));
            payload.put("model", described.model());
            payload.put("host", described.host());
            payload.put("apiKey", checked.newKey() != null ? "replaced" : checked.keptKey() != null ? "kept" : "none");
            payload.put("backgroundSummaries", draft.backgroundSummaries() == null ? "auto" : draft.backgroundSummaries());

            String encrypted = checked.keptKey();
            if (checked.newKey() != null) {
                if (!crypto.isAvailable()) {
                    throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "KUBEMIND_ENCRYPTION_KEY is not configured on the server, so an API key can't be stored securely.");
                }
                encrypted = crypto.encrypt(checked.newKey());
            }
            repository.save(new AiSettings(checked.kind(), checked.model(), checked.baseUrl(), encrypted,
                draft.backgroundSummaries(), username));
            auditService.record(username, null, "UPDATE_AI_SETTINGS", "AiSettings", payload, true, null);
            return view();
        } catch (RuntimeException e) {
            auditService.record(username, null, "UPDATE_AI_SETTINGS", "AiSettings", payload, false,
                e instanceof ResponseStatusException r ? r.getReason() : e.getMessage());
            throw e;
        }
    }

    /**
     * Sends one short message with the settings as typed, without saving them.
     * Says only whether an answer came back, never what it was: the address is
     * free text, and echoing the reply would turn this into a way to read pages
     * from inside the server's network.
     */
    public TestResult test(Draft draft) {
        requireEditable();
        Checked checked = check(draft);
        String key = checked.newKey() != null ? checked.newKey()
            : checked.keptKey() != null ? models.decryptKey(repository.findById(AiSettings.ID).orElseThrow()) : "";
        AiProvider provider = models.resolve(checked.kind(), checked.model(), checked.baseUrl(), key);
        long start = System.nanoTime();
        try {
            // Streamed, because only that way there is a limit on the wait. Chat and the YAML helpers stream too.
            List<String> answer = factory.create(provider).prompt().user("Reply with the single word OK.")
                .stream().content().collectList().block(TEST_TIMEOUT);
            if (answer == null || String.join("", answer).isBlank()) {
                return new TestResult(false, provider.label() + " accepted the request but sent back no text.");
            }
            return new TestResult(true, String.format(Locale.ROOT, "%s answered with %s in %.1f s.",
                provider.label(), provider.model(), (System.nanoTime() - start) / 1e9));
        } catch (Exception e) {
            log.warn("AI connection test failed: {}", AiFailure.forLog(e));
            return new TestResult(false, AiFailure.of(e, provider).message());
        }
    }

    /** @param newKey as typed, or null; @param keptKey the saved one, still encrypted, or null */
    private record Checked(AiProvider.Kind kind, String model, String baseUrl, String newKey, String keptKey) {}

    private Checked check(Draft draft) {
        AiProvider.Kind kind = AiProvider.Kind.named(trim(draft.provider()))
            .orElseThrow(() -> bad("Choose a provider: ollama, openai or anthropic."));
        String model = trim(draft.model());
        String baseUrl = AiProvider.stripTrailingSlashes(trim(draft.baseUrl()));
        String key = trim(draft.apiKey());

        if (model.length() > MAX_MODEL) throw bad("The model name is too long.");
        if (model.isEmpty() && kind != AiProvider.Kind.OLLAMA) {
            throw bad("Enter a model your account can use. There is no default, because the model decides what each request costs.");
        }
        if (!baseUrl.isEmpty()) {
            if (baseUrl.length() > MAX_URL || !AiProvider.isPlainHttpUrl(baseUrl)) {
                throw bad("The address must be a plain http(s) URL without credentials or a query string, "
                    + "for example https://openrouter.ai/api/v1.");
            }
            if (CloudMetadata.isMetadataHost(URI.create(baseUrl).getHost())) throw bad("This address is not allowed.");
        }

        if (kind == AiProvider.Kind.OLLAMA) return new Checked(kind, model, baseUrl, null, null);
        if (!key.isEmpty()) {
            if (key.length() > MAX_KEY || !PRINTABLE.matcher(key).matches()) {
                throw bad("This doesn't look like an API key: it contains spaces or unusual characters, or is too long.");
            }
            return new Checked(kind, model, baseUrl, key, null);
        }

        String address = models.resolve(kind, model, baseUrl, "").baseUrl();
        AiSettings saved = repository.findById(AiSettings.ID).orElse(null);
        boolean hasSavedKey = saved != null && saved.getApiKeyEncrypted() != null;
        if (hasSavedKey && saved.getKind() == kind && models.resolve(saved, "").baseUrl().equals(address)) {
            models.decryptKey(saved); // "kept" must not mean keeping one that no longer works
            return new Checked(kind, model, baseUrl, null, saved.getApiKeyEncrypted());
        }
        if (AiProvider.needsKey(kind, address)) {
            throw bad(hasSavedKey
                ? "Enter the API key. The saved one belongs to a different provider or address and isn't sent elsewhere."
                : "Enter an API key.");
        }
        return new Checked(kind, model, baseUrl, null, null);
    }

    private void requireEditable() {
        if (models.setByEnvironment()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "The AI provider is set by KUBEMIND_AI_PROVIDER on the server and can't be changed here.");
        }
    }

    private static ResponseStatusException bad(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private static String nameOf(AiProvider.Kind kind) {
        return kind.name().toLowerCase(Locale.ROOT);
    }
}
