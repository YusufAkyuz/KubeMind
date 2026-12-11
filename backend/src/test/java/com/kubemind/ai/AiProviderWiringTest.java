package com.kubemind.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.model.anthropic.autoconfigure.AnthropicChatAutoConfiguration;
import org.springframework.ai.model.chat.client.autoconfigure.ChatClientAutoConfiguration;
import org.springframework.ai.model.ollama.autoconfigure.OllamaChatAutoConfiguration;
import org.springframework.ai.model.ollama.autoconfigure.OllamaEmbeddingAutoConfiguration;
import org.springframework.ai.model.openai.autoconfigure.OpenAiAudioSpeechAutoConfiguration;
import org.springframework.ai.model.openai.autoconfigure.OpenAiAudioTranscriptionAutoConfiguration;
import org.springframework.ai.model.openai.autoconfigure.OpenAiChatAutoConfiguration;
import org.springframework.ai.model.openai.autoconfigure.OpenAiEmbeddingAutoConfiguration;
import org.springframework.ai.model.openai.autoconfigure.OpenAiImageAutoConfiguration;
import org.springframework.ai.model.openai.autoconfigure.OpenAiModerationAutoConfiguration;
import org.springframework.ai.retry.autoconfigure.SpringAiRetryAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * Boots the real application.yml against a stand-in for the provider's API and
 * looks at what goes over the wire. Mocking ChatClient would skip everything
 * that can go wrong here: which starter switches itself on, and which of the
 * library's defaults end up in the request.
 */
class AiProviderWiringTest {

    private static final String KEY = "sk-test-key";
    private static final String ANSWER = "It is OOMKilled";

    private record Received(String path, String authorization, String apiKey, JsonNode body) {}

    private final AtomicReference<Received> received = new AtomicReference<>();
    private HttpServer server;
    private volatile int status = 200;
    private volatile String contentType = "application/json";
    private volatile String response = "";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withConfiguration(AutoConfigurations.of(
            ChatClientAutoConfiguration.class, SpringAiRetryAutoConfiguration.class,
            OllamaChatAutoConfiguration.class, OllamaEmbeddingAutoConfiguration.class,
            OpenAiChatAutoConfiguration.class, OpenAiEmbeddingAutoConfiguration.class,
            OpenAiImageAutoConfiguration.class, OpenAiModerationAutoConfiguration.class,
            OpenAiAudioSpeechAutoConfiguration.class, OpenAiAudioTranscriptionAutoConfiguration.class,
            AnthropicChatAutoConfiguration.class))
        .withUserConfiguration(AiModelFactory.class);

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            received.set(new Received(exchange.getRequestURI().getPath(),
                exchange.getRequestHeaders().getFirst("Authorization"),
                exchange.getRequestHeaders().getFirst("x-api-key"),
                new ObjectMapper().readTree(exchange.getRequestBody())));
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", contentType);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private ApplicationContextRunner with(String provider, String path) {
        return runner.withPropertyValues("kubemind.ai.provider=" + provider, "kubemind.ai.api-key=" + KEY,
            "kubemind.ai.model=some-model",
            "kubemind.ai.base-url=http://127.0.0.1:" + server.getAddress().getPort() + path);
    }

    private void streams(String... events) {
        contentType = "text/event-stream";
        response = String.join("", events);
    }

    private static String event(String json) {
        return "data: " + json + "\n\n";
    }

    /** Chat is ours to build; a starter adding its own model would need a key the environment may not have. */
    @Test
    void noStarterBringsAChatModelAndEmbeddingsStayLocal() {
        for (String provider : List.of("", "ollama", "openai", "anthropic")) {
            with(provider, "").run(context -> {
                assertThat(context).hasNotFailed().doesNotHaveBean(ChatModel.class).hasSingleBean(EmbeddingModel.class);
                assertThat(context.getBean(EmbeddingModel.class).getClass().getSimpleName()).isEqualTo("OllamaEmbeddingModel");
            });
        }
    }

    @Test
    void ollamaGetsItsModelAndTemperature() {
        contentType = "application/x-ndjson";
        response = "{\"model\":\"m\",\"message\":{\"role\":\"assistant\",\"content\":\"" + ANSWER + "\"},\"done\":true}\n";

        runner.withPropertyValues("spring.ai.ollama.base-url=http://127.0.0.1:" + server.getAddress().getPort(),
            "spring.ai.ollama.chat.options.model=local-model").run(context -> {
                assertThat(stream(client(context))).isEqualTo(ANSWER);
                assertThat(received.get().body().get("model").asText()).isEqualTo("local-model");
                assertThat(received.get().body().get("options").get("temperature").asDouble()).isEqualTo(0.2);
            });
    }

    @Test
    void anthropicRequestCarriesNoTemperatureAndRoomForAWholeManifest() {
        // Reasoning first, as current Claude models answer by default.
        response = """
            {"id":"1","type":"message","role":"assistant","model":"some-model","stop_reason":"end_turn",
             "content":[{"type":"thinking","thinking":"","signature":"sig"},{"type":"text","text":"%s"}],
             "usage":{"input_tokens":1,"output_tokens":1}}""".formatted(ANSWER);

        with("anthropic", "/v1").run(context -> {
            String answer = client(context).prompt().user("why?").call().content();

            assertThat(answer).isEqualTo(ANSWER);
            assertThat(received.get().path()).isEqualTo("/v1/messages");
            assertThat(received.get().apiKey()).isEqualTo(KEY);
            assertThat(received.get().body().get("model").asText()).isEqualTo("some-model");
            assertThat(received.get().body().get("max_tokens").asInt()).isEqualTo(AiModelFactory.ANTHROPIC_MAX_TOKENS);
            assertThat(received.get().body().hasNonNull("temperature")).isFalse();
        });
    }

    @Test
    void anthropicStreamSkipsTheReasoningAndDeliversTheAnswer() {
        streams(
            event("{\"type\":\"message_start\",\"message\":{\"id\":\"1\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"m\",\"content\":[],\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}}"),
            event("{\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"thinking\",\"thinking\":\"\",\"signature\":\"\"}}"),
            event("{\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"PRIVATE\"}}"),
            event("{\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"signature_delta\",\"signature\":\"sig\"}}"),
            event("{\"type\":\"content_block_stop\",\"index\":0}"),
            event("{\"type\":\"content_block_start\",\"index\":1,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}"),
            event("{\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"text_delta\",\"text\":\"It is \"}}"),
            event("{\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"text_delta\",\"text\":\"OOMKilled\"}}"),
            event("{\"type\":\"content_block_stop\",\"index\":1}"),
            event("{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},\"usage\":{\"output_tokens\":2}}"),
            event("{\"type\":\"message_stop\"}"));

        with("anthropic", "").run(context ->
            assertThat(stream(client(context))).isEqualTo(ANSWER));
    }

    @Test
    void openAiRequestCarriesNoTemperatureAndStreams() {
        streams(
            event("{\"id\":\"1\",\"object\":\"chat.completion.chunk\",\"model\":\"m\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"It is \"}}]}"),
            event("{\"id\":\"1\",\"object\":\"chat.completion.chunk\",\"model\":\"m\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"OOMKilled\"},\"finish_reason\":\"stop\"}]}"),
            event("[DONE]"));

        with("openai", "").run(context -> {
            assertThat(stream(client(context))).isEqualTo(ANSWER);
            assertThat(received.get().path()).isEqualTo("/v1/chat/completions");
            assertThat(received.get().authorization()).isEqualTo("Bearer " + KEY);
            assertThat(received.get().body().get("model").asText()).isEqualTo("some-model");
            assertThat(received.get().body().hasNonNull("temperature")).isFalse();
        });
    }

    @Test
    void aCompatibleServersBaseUrlIsUsedAsDocumented() {
        streams(event("{\"id\":\"1\",\"object\":\"chat.completion.chunk\",\"model\":\"m\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}"),
            event("[DONE]"));

        with("openai", "/api/v1").run(context -> {
            stream(client(context));
            assertThat(received.get().path()).isEqualTo("/api/v1/chat/completions");
        });
    }

    /** The libraries report a refusal four different ways; each has to end up as the same advice. */
    @Test
    void aRefusedKeyIsRecognisedHoweverTheClientReportsIt() {
        status = 401;
        response = "{\"error\":{\"message\":\"Incorrect API key provided: sk-te*****key\"}}";

        for (String provider : List.of("openai", "anthropic")) {
            with(provider, "").run(context -> {
                ChatClient client = client(context);
                AiProvider configured = AiProvider.from(context.getEnvironment());
                for (Throwable thrown : List.of(
                    catchThrowable(() -> client.prompt().user("why?").call().content()),
                    catchThrowable(() -> stream(client)))) {
                    AiFailure failure = AiFailure.of(thrown, configured);
                    assertThat(failure.message()).contains("refused the API key").doesNotContain("sk-te");
                    // A 401 from here would log the user out of KubeMind.
                    assertThat(failure.status().value()).isEqualTo(503);
                }
            });
        }
    }

    @Test
    void anUnreachableProviderIsNotBlamedOnOllama() {
        server.stop(0);
        with("openai", "").run(context -> {
            Throwable thrown = catchThrowable(() -> stream(client(context)));
            assertThat(AiFailure.of(thrown, AiProvider.from(context.getEnvironment())).message())
                .contains("Can't reach 127.0.0.1").doesNotContain("Ollama");
        });
    }

    private static ChatClient client(ApplicationContext context) {
        return context.getBean(AiModelFactory.class).create(AiProvider.from(context.getEnvironment()));
    }

    private static String stream(ChatClient client) {
        return String.join("", client.prompt().user("why?").stream().content().collectList().block());
    }
}
