package com.kubemind.ai;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * "Edit with AI" for the YAML editor: given the manifest currently in the
 * editor and a plain-English instruction, streams back the whole updated
 * manifest. Advisory only — the user still reviews the result and clicks
 * Apply themselves; nothing here touches the cluster.
 *
 * The editor holds the live object, credentials and all (a Secret's data, a
 * container's inline env values), so the manifest is masked before the model
 * sees it and the real values are put back into what the model returns — see
 * {@link ManifestCredentialMask}.
 */
@RestController
@RequestMapping("/api/clusters/{clusterId}/resources")
@PreAuthorize("@clusterAccessService.canWrite(authentication, #clusterId)")
public class AiYamlEditController {

    private static final Logger log = LoggerFactory.getLogger(AiYamlEditController.class);

    private static final String EDIT_SYSTEM = """
        You are editing an existing Kubernetes manifest inside KubeMind, a cluster dashboard.
        You are given the CURRENT YAML and an instruction describing the desired change.

        Rules:
        - Output the FULL updated YAML manifest — the whole object, not a diff or patch.
        - Output ONLY the YAML. No explanations, no markdown code fences.
        - Keep the same kind, metadata.name, and metadata.namespace unless the instruction
          explicitly asks to change one of them.
        - Preserve everything in the manifest that the instruction doesn't ask you to change.
        - Values written as __KUBEMIND_REDACTED_1__, __KUBEMIND_REDACTED_2__, ... are
          credentials that are hidden from you. Copy each one through exactly as written,
          in the same place. Never guess, reword, or drop one unless the instruction
          explicitly asks you to remove that field.
        - Common mistakes the API server will reject — avoid these:
          - "spec.ports[].nodePort" is only legal when "spec.type" is "NodePort" or
            "LoadBalancer".
          - selector labels on a Service/Deployment/StatefulSet must match the pod
            template's labels.
        - If the instruction is unclear or cannot be safely applied, output the ORIGINAL
          YAML unchanged, followed by a single trailing YAML comment line starting with
          "# " explaining why.""";

    private final ChatClient chatClient;
    private final AiProvider provider;

    public AiYamlEditController(ChatClient chatClient, AiProvider provider) {
        this.chatClient = chatClient;
        this.provider = provider;
    }

    public record EditRequest(
        @NotBlank @Size(max = 40_000) String yaml,
        @NotBlank @Size(max = 1_000) String instruction
    ) {}

    @PostMapping(value = "/ai-edit", produces = MediaType.TEXT_PLAIN_VALUE + ";charset=UTF-8")
    public StreamingResponseBody editWithAi(@PathVariable long clusterId, @Valid @RequestBody EditRequest request) {
        ManifestCredentialMask.Masked masked;
        try {
            masked = ManifestCredentialMask.mask(request.yaml());
        } catch (ManifestCredentialMask.UnmaskableManifestException e) {
            // Fails closed, before any stream opens: a manifest that can't be
            // inspected doesn't go to the model.
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }

        String userMessage = "CURRENT YAML:\n" + masked.yaml() + "\n\nINSTRUCTION: " + request.instruction();
        return out -> {
            // Tokens are held back until their line is complete: a placeholder
            // split across two of them couldn't be recognised, and it would
            // reach the editor in place of the value it stands for.
            StringBuilder pending = new StringBuilder();
            Exception failure = null;
            try {
                chatClient.prompt()
                    .system(EDIT_SYSTEM)
                    .user(userMessage)
                    .stream()
                    .content()
                    .doOnNext(token -> {
                        if (token == null) return;
                        pending.append(token);
                        int lineEnd = pending.lastIndexOf("\n");
                        if (lineEnd >= 0) {
                            AiStreaming.writeChunk(out, masked.restore(pending.substring(0, lineEnd + 1)));
                            pending.delete(0, lineEnd + 1);
                        }
                    })
                    .blockLast();
            } catch (Exception e) {
                failure = e;
            }

            try {
                AiStreaming.writeChunk(out, masked.restore(pending.toString()));
            } catch (Exception clientGone) {
                // Nothing left to deliver it to.
            }
            if (failure != null) {
                log.warn("AI edit stream failed: {}", AiFailure.forLog(failure));
                AiStreaming.writeFallbackSafely(out, failure, provider);
            }
        };
    }
}
