package com.kubemind.ai;

import com.kubemind.cluster.CryptoService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.Locale;
import java.util.Optional;

/**
 * Which model answers right now. Everything that calls a model asks here, once
 * per request, so a change in the AI settings applies to the next request
 * without a restart — on every replica, since the row is read each time. That
 * costs one small query next to a model call that takes seconds.
 *
 * <p>{@code KUBEMIND_AI_PROVIDER} wins over the saved settings when it is set, so
 * a deployment managed as code can't be changed behind its back.
 */
@Service
public class AiModels {

    private static final Logger log = LoggerFactory.getLogger(AiModels.class);

    /** One pair, so that an error or a saved answer is attributed to the model that was actually asked. */
    public record Active(AiProvider provider, ChatClient client) {}

    private final AiSettingsRepository repository;
    private final CryptoService crypto;
    private final AiModelFactory factory;
    private final AiProvider startupProvider;
    private final boolean setByEnvironment;
    private final Optional<Boolean> environmentSummaries;

    private volatile Active active;

    /** Checks the environment here, so a missing key is a clear message on boot rather than on somebody's first click. */
    public AiModels(AiSettingsRepository repository, CryptoService crypto, AiModelFactory factory, Environment env) {
        this.repository = repository;
        this.crypto = crypto;
        this.factory = factory;
        this.startupProvider = AiProvider.from(env);
        this.setByEnvironment = AiProvider.isSet(env);
        this.environmentSummaries = summariesFrom(env.getProperty("kubemind.ai.background-summaries"));
    }

    /** @throws ResponseStatusException 503 when the saved key can't be decrypted */
    public Active current() {
        AiProvider wanted = saved().map(s -> resolve(s, decryptKey(s))).orElse(startupProvider);
        Active known = active;
        if (known != null && known.provider().equals(wanted)) return known;

        Active built = new Active(wanted, factory.create(wanted));
        active = built;
        log.info("AI provider: {} (model {}, host {}). Redacted cluster context, chat messages and logs are sent "
            + "there; embeddings stay on Ollama.", wanted.label(), wanted.model(), wanted.host());
        return built;
    }

    /** {@link #current()} without its key or client, for saying where requests go. Works even if the key is unreadable. */
    public AiProvider describe() {
        return saved().map(s -> resolve(s, "")).orElse(startupProvider);
    }

    /**
     * Whether the incident summary, the one model call nobody clicks for, may
     * run. Unless decided explicitly, only while the model is on the private
     * network: sending cluster data out — and paying for it — every time a
     * warning count moves should be somebody's decision.
     */
    public boolean backgroundSummaries() {
        Optional<AiSettings> saved = saved();
        return environmentSummaries
            .or(() -> saved.map(AiSettings::getBackgroundSummaries))
            .orElseGet(() -> !saved.map(s -> resolve(s, "")).orElse(startupProvider).external());
    }

    boolean setByEnvironment() {
        return setByEnvironment;
    }

    /** Set by the environment, or else the Ollama that applies until an admin saves something. */
    AiProvider startupProvider() {
        return startupProvider;
    }

    /** Empty unless KUBEMIND_AI_BACKGROUND_SUMMARIES is set. */
    Optional<Boolean> environmentSummaries() {
        return environmentSummaries;
    }

    /** What a saved setting means once blanks are filled in. */
    AiProvider resolve(AiSettings settings, String apiKey) {
        return resolve(settings.getKind(), settings.getModel(), settings.getBaseUrl(), apiKey);
    }

    AiProvider resolve(AiProvider.Kind kind, String model, String baseUrl, String apiKey) {
        // While the environment doesn't name a provider, the startup one is the Ollama it does describe.
        boolean ollama = kind == AiProvider.Kind.OLLAMA;
        return new AiProvider(kind,
            ollama && model.isEmpty() ? startupProvider.model() : model,
            !baseUrl.isEmpty() ? baseUrl : ollama ? startupProvider.baseUrl() : kind.defaultBaseUrl(),
            apiKey);
    }

    String decryptKey(AiSettings settings) {
        if (settings.getApiKeyEncrypted() == null) return "";
        try {
            return crypto.decrypt(settings.getApiKeyEncrypted());
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "The saved AI API key can't be read, because KUBEMIND_ENCRYPTION_KEY has changed or is missing. "
                + "An administrator has to enter the key again in the AI settings.");
        }
    }

    /** Empty while the environment decides, whatever the table says. */
    private Optional<AiSettings> saved() {
        return setByEnvironment ? Optional.empty() : repository.findById(AiSettings.ID);
    }

    private static Optional<Boolean> summariesFrom(String setting) {
        return switch (setting == null ? "" : setting.trim().toLowerCase(Locale.ROOT)) {
            case "" -> Optional.empty();
            case "true" -> Optional.of(true);
            case "false" -> Optional.of(false);
            default -> throw new IllegalStateException(
                "KUBEMIND_AI_BACKGROUND_SUMMARIES must be true, false, or left unset.");
        };
    }
}
