package com.kubemind.ai;

import io.micrometer.observation.ObservationRegistry;
import org.springframework.ai.anthropic.AnthropicChatModel;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.anthropic.api.AnthropicApi;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaOptions;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResponseErrorHandler;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

import java.net.URI;

/**
 * Builds the client for an {@link AiProvider}. By hand rather than through
 * Spring AI's auto-configuration, which reads its properties once at startup:
 * an admin can change the provider while the app runs.
 *
 * <p>No temperature for the hosted APIs: current Claude and OpenAI reasoning
 * models answer one with a 400.
 */
@Component
public class AiModelFactory {

    /**
     * Room for a full manifest plus the model's reasoning, which counts against
     * the same limit. Spring AI's default of 500 cuts an edited Deployment off
     * halfway, and half a manifest looks like an edit.
     */
    static final int ANTHROPIC_MAX_TOKENS = 16_000;

    private final ObjectProvider<RestClient.Builder> restClients;
    private final ObjectProvider<WebClient.Builder> webClients;
    private final RetryTemplate retryTemplate;
    private final ResponseErrorHandler errorHandler;
    private final ObservationRegistry observations;
    private final double ollamaTemperature;

    public AiModelFactory(ObjectProvider<RestClient.Builder> restClients, ObjectProvider<WebClient.Builder> webClients,
                          RetryTemplate retryTemplate, ResponseErrorHandler errorHandler,
                          ObjectProvider<ObservationRegistry> observations,
                          @Value("${spring.ai.ollama.chat.options.temperature}") double ollamaTemperature) {
        this.restClients = restClients;
        this.webClients = webClients;
        this.retryTemplate = retryTemplate;
        this.errorHandler = errorHandler;
        this.observations = observations.getIfAvailable(() -> ObservationRegistry.NOOP);
        this.ollamaTemperature = ollamaTemperature;
    }

    ChatClient create(AiProvider provider) {
        ChatModel model = switch (provider.kind()) {
            case OLLAMA -> ollama(provider);
            case OPENAI -> openAi(provider);
            case ANTHROPIC -> anthropic(provider);
        };
        return ChatClient.builder(model)
            .defaultSystem(AiConfig.SYSTEM_PROMPT).defaultAdvisors(new ThinkingFilter()).build();
    }

    private ChatModel ollama(AiProvider provider) {
        return OllamaChatModel.builder()
            .ollamaApi(OllamaApi.builder().baseUrl(provider.baseUrl())
                .restClientBuilder(restClient()).webClientBuilder(webClient())
                .responseErrorHandler(errorHandler).build())
            .defaultOptions(OllamaOptions.builder().model(provider.model()).temperature(ollamaTemperature).build())
            .retryTemplate(retryTemplate).observationRegistry(observations)
            .build();
    }

    private ChatModel openAi(AiProvider provider) {
        return OpenAiChatModel.builder()
            .openAiApi(OpenAiApi.builder().baseUrl(provider.baseUrl())
                .completionsPath(openAiPath(provider.baseUrl()))
                // The client insists on a value; a keyless server ignores it.
                .apiKey(provider.apiKey().isEmpty() ? "none" : provider.apiKey())
                .restClientBuilder(restClient()).webClientBuilder(webClient())
                .responseErrorHandler(errorHandler).build())
            .defaultOptions(OpenAiChatOptions.builder().model(provider.model()).build())
            .retryTemplate(retryTemplate).observationRegistry(observations)
            .build();
    }

    private ChatModel anthropic(AiProvider provider) {
        return AnthropicChatModel.builder()
            .anthropicApi(AnthropicApi.builder().baseUrl(provider.baseUrl().replaceAll("/v1$", ""))
                .apiKey(provider.apiKey())
                .restClientBuilder(restClient()).webClientBuilder(webClient())
                .responseErrorHandler(errorHandler).build())
            .defaultOptions(AnthropicChatOptions.builder().model(provider.model()).maxTokens(ANTHROPIC_MAX_TOKENS).build())
            .retryTemplate(retryTemplate).observationRegistry(observations)
            .build();
    }

    /**
     * Compatible servers document their base URL the way OpenAI's own SDKs take
     * it, version included ({@code https://openrouter.ai/api/v1}). Spring AI
     * would append a second {@code /v1}.
     */
    static String openAiPath(String baseUrl) {
        String path = URI.create(baseUrl).getPath();
        return path == null || path.isEmpty() ? "/v1/chat/completions" : "/chat/completions";
    }

    private RestClient.Builder restClient() {
        return restClients.getIfAvailable(RestClient::builder);
    }

    private WebClient.Builder webClient() {
        return webClients.getIfAvailable(WebClient::builder);
    }
}
