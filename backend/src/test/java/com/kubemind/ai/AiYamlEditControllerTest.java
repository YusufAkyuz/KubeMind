package com.kubemind.ai;

import com.kubemind.ai.AiYamlEditController.EditRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AiYamlEditControllerTest {

    private static final String SECRET = """
        apiVersion: v1
        kind: Secret
        metadata:
          name: db
          namespace: default
        data:
          password: aHVudGVyMg==
          endpoint: ZGIuaW50ZXJuYWw=
        """;

    private ChatClient chatClient;
    private AiYamlEditController controller;

    @BeforeEach
    void setUp() {
        chatClient = mock(ChatClient.class, RETURNS_DEEP_STUBS);
        AiModels models = mock(AiModels.class);
        when(models.current()).thenReturn(new AiModels.Active(
            new AiProvider(AiProvider.Kind.OLLAMA, "test-model", "http://localhost:11434", ""), chatClient));
        controller = new AiYamlEditController(models);
    }

    private void modelReplies(String... tokens) {
        when(chatClient.prompt().system(anyString()).user(anyString()).stream().content())
            .thenReturn(Flux.just(tokens));
    }

    /** Everything handed to the model as the user message (stubbing the chain counts as a call too). */
    private String promptSentToModel() {
        ArgumentCaptor<String> user = ArgumentCaptor.forClass(String.class);
        verify(chatClient.prompt().system(anyString()), atLeastOnce()).user(user.capture());
        return String.join("\n", user.getAllValues());
    }

    private String edit(String yaml, String instruction) throws Exception {
        var out = new ByteArrayOutputStream();
        controller.editWithAi(0L, new EditRequest(yaml, instruction)).writeTo(out);
        return out.toString(StandardCharsets.UTF_8);
    }

    @Test
    void secretValuesNeverReachTheModel() throws Exception {
        modelReplies("kind: Secret\n");

        edit(SECRET, "add the label team=payments");

        assertThat(promptSentToModel())
            .doesNotContain("aHVudGVyMg==")
            .doesNotContain("ZGIuaW50ZXJuYWw=")
            // The model still gets the shape it has to hand back, and the instruction.
            .contains("kind: Secret").contains("password: __KUBEMIND_REDACTED_1__")
            .contains("add the label team=payments");
    }

    @Test
    void realValuesArePutBackEvenWhenAPlaceholderArrivesInPieces() throws Exception {
        modelReplies(
            "kind: Secret\nmetadata:\n  labels:\n    team: payments\ndata:\n  password: __KUBEMIND_RED",
            "ACTED_1__\n  endpoint: __KUBEMIND_REDACTED_2",
            "__");

        String result = edit(SECRET, "add the label team=payments");

        assertThat(result).isEqualTo("""
            kind: Secret
            metadata:
              labels:
                team: payments
            data:
              password: aHVudGVyMg==
              endpoint: ZGIuaW50ZXJuYWw=""");
    }

    @Test
    void aPlaceholderTheModelInventedIsLeftForApplyToRefuse() throws Exception {
        modelReplies("data:\n  password: __KUBEMIND_REDACTED_9__\n");

        // Passed through as-is: ManifestValidation refuses to apply it.
        assertThat(edit(SECRET, "rotate it")).isEqualTo("data:\n  password: __KUBEMIND_REDACTED_9__\n");
    }

    @Test
    void whatTheModelProducedBeforeFailingIsStillDeliveredRestored() throws Exception {
        when(chatClient.prompt().system(anyString()).user(anyString()).stream().content())
            .thenReturn(Flux.concat(
                Flux.just("data:\n  password: __KUBEMIND_REDACTED_1__"),
                Flux.error(new IllegalStateException("connection reset"))));

        String result = edit(SECRET, "anything");

        assertThat(result).startsWith("data:\n  password: aHVudGVyMg==");
        assertThat(result).contains("AI service is unavailable");
    }

    @Test
    void unparseableYamlIsRefusedBeforeTheModelIsCalled() {
        String broken = "kind: Secret\ndata:\n  password: aHVudGVyMg==\n   oops: [unclosed\n";

        assertThatThrownBy(() -> controller.editWithAi(0L, new EditRequest(broken, "fix the indentation")))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("400")
            .hasMessageContaining("doesn't parse");
        verifyNoInteractions(chatClient);
    }

    @Test
    void theRefusalReachesTheBrowserAsTheUsualJsonError() throws Exception {
        // The endpoint declares text/plain for its stream; the reason it refused
        // still has to arrive as { "error": ... }, which is where the editor reads it.
        var mvc = MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new com.kubemind.common.ApiExceptionHandler())
            .build();

        mvc.perform(post("/api/clusters/0/resources/ai-edit")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"yaml\":\"data:\\n  a: [unclosed\\n\",\"instruction\":\"fix it\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("doesn't parse")));
    }
}
