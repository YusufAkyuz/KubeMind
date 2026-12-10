package com.kubemind.ai;

import org.springframework.core.env.Environment;

import java.net.URI;
import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Which model answers, and where: resolved once from {@code kubemind.ai.*} and
 * checked at startup, so a missing key is a clear message on boot rather than a
 * 401 on somebody's first click.
 *
 * <p>Only <em>chat</em> is selectable. Embeddings always come from Ollama: the
 * pgvector column is sized for that model, and Anthropic has no embeddings API.
 *
 * @param apiKey never logged or returned by any endpoint; {@link #toString} omits it
 */
public record AiProvider(Kind kind, String model, String baseUrl, String apiKey) {

    private static final String UNKNOWN_HOST = "unknown host";

    /** Loopback and the RFC 1918 ranges. */
    private static final Pattern PRIVATE_IPV4 = Pattern.compile(
        "(?:127|10)(?:\\.\\d{1,3}){3}|192\\.168(?:\\.\\d{1,3}){2}|172\\.(?:1[6-9]|2\\d|3[01])(?:\\.\\d{1,3}){2}");

    public enum Kind {
        OLLAMA("Ollama", ""),
        /** Also anything else speaking the OpenAI API: vLLM, LiteLLM, OpenRouter. */
        OPENAI("OpenAI", "https://api.openai.com"),
        ANTHROPIC("Anthropic", "https://api.anthropic.com");

        private final String label;
        private final String defaultBaseUrl;

        Kind(String label, String defaultBaseUrl) {
            this.label = label;
            this.defaultBaseUrl = defaultBaseUrl;
        }
    }

    /** @throws IllegalStateException naming the variable to fix; never quotes the key */
    static AiProvider from(Environment env) {
        Kind kind = kind(read(env, "kubemind.ai.provider"));
        if (kind == Kind.OLLAMA) {
            return new AiProvider(kind, read(env, "spring.ai.ollama.chat.options.model"),
                read(env, "spring.ai.ollama.base-url"), "");
        }

        String configuredUrl = read(env, "kubemind.ai.base-url");
        String baseUrl = stripTrailingSlashes(configuredUrl.isEmpty() ? kind.defaultBaseUrl : configuredUrl);
        requireHttpUrl(baseUrl);

        String apiKey = read(env, "kubemind.ai.api-key");
        if (apiKey.isEmpty()) {
            // A self-hosted OpenAI-compatible server commonly has no auth at all;
            // the hosted APIs always do.
            if (kind != Kind.OPENAI || configuredUrl.isEmpty()) {
                throw new IllegalStateException("KUBEMIND_AI_PROVIDER=" + kind.name().toLowerCase(Locale.ROOT)
                    + " needs an API key: set KUBEMIND_AI_API_KEY.");
            }
        }

        // No default on purpose: the model decides what each click costs, and
        // any name written here would go stale.
        String model = read(env, "kubemind.ai.model");
        if (model.isEmpty()) {
            throw new IllegalStateException("KUBEMIND_AI_PROVIDER=" + kind.name().toLowerCase(Locale.ROOT)
                + " needs a model: set KUBEMIND_AI_MODEL to one your account can use.");
        }
        return new AiProvider(kind, model, baseUrl, apiKey);
    }

    /** The name to show people. A custom endpoint is named by its host: "OpenAI" would be a false statement. */
    public String label() {
        return kind == Kind.OPENAI && !baseUrl.equals(kind.defaultBaseUrl) ? host() : kind.label;
    }

    public String host() {
        try {
            String host = URI.create(baseUrl).getHost();
            return host != null ? host : UNKNOWN_HOST;
        } catch (IllegalArgumentException e) {
            return UNKNOWN_HOST;
        }
    }

    /**
     * Whether requests leave the machine or private network KubeMind runs in.
     * Judged by the host, not the provider: Ollama can be pointed at someone
     * else's server, and an OpenAI-compatible one is often in the same cluster.
     * Goes by the name alone, and anything not clearly private counts as outside —
     * a needless notice is the cheaper mistake.
     */
    public boolean external() {
        String host = host().toLowerCase(Locale.ROOT);
        if (host.startsWith("[")) {
            return !(host.equals("[::1]") || host.startsWith("[fc") || host.startsWith("[fd"));
        }
        if (PRIVATE_IPV4.matcher(host).matches()) return false;
        boolean privateName = !host.contains(".") // a compose service or a Kubernetes Service in our namespace
            || host.endsWith(".svc") || host.endsWith(".svc.cluster.local")
            || host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal");
        // host() couldn't tell: say so by assuming the worst.
        return !privateName || host.equals(UNKNOWN_HOST);
    }

    /** What makes one diagnosis not interchangeable with another for the same resource state. */
    String cacheScope() {
        return kind.name().toLowerCase(Locale.ROOT) + "|" + host() + "|" + model;
    }

    /** A record's generated toString would print the key into the first log line that mentions it. */
    @Override
    public String toString() {
        return "AiProvider[" + kind + ", model=" + model + ", host=" + host() + "]";
    }

    private static Kind kind(String value) {
        if (value.isEmpty()) return Kind.OLLAMA;
        return Arrays.stream(Kind.values())
            .filter(k -> k.name().equalsIgnoreCase(value))
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("KUBEMIND_AI_PROVIDER is '" + value + "', but must be one of: "
                + Arrays.stream(Kind.values()).map(k -> k.name().toLowerCase(Locale.ROOT)).collect(Collectors.joining(", "))
                + "."));
    }

    private static void requireHttpUrl(String url) {
        boolean valid;
        try {
            URI uri = URI.create(url);
            valid = uri.getHost() != null && uri.getUserInfo() == null
                && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()));
        } catch (IllegalArgumentException e) {
            valid = false;
        }
        if (!valid) {
            // Not echoed back: a URL with credentials in it is one way to get here.
            throw new IllegalStateException("KUBEMIND_AI_BASE_URL must be a plain http(s) URL without credentials, "
                + "for example https://openrouter.ai/api/v1.");
        }
    }

    private static String stripTrailingSlashes(String url) {
        return url.replaceAll("/+$", "");
    }

    private static String read(Environment env, String key) {
        String value = env.getProperty(key);
        return value == null ? "" : value.trim();
    }
}
