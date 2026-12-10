package com.kubemind.ai;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.core.Ordered;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;

/**
 * Drops a Claude model's reasoning blocks, leaving the answer.
 *
 * <p>Spring AI returns each block as its own result and {@code content()} reads
 * the first one. Current Claude models reason by default, so that first one is
 * the reasoning — normally empty text, which Explain reported as "the model
 * returned an empty response" with the answer sitting right behind it.
 */
class ThinkingFilter implements CallAdvisor, StreamAdvisor {

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        return answerOnly(chain.nextCall(request));
    }

    @Override
    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        return chain.nextStream(request).map(ThinkingFilter::answerOnly);
    }

    private static ChatClientResponse answerOnly(ChatClientResponse response) {
        ChatResponse chat = response.chatResponse();
        if (chat == null || chat.getResults().stream().noneMatch(ThinkingFilter::isReasoning)) return response;
        List<Generation> answer = chat.getResults().stream().filter(g -> !isReasoning(g)).toList();
        return response.mutate().chatResponse(new ChatResponse(answer, chat.getMetadata())).build();
    }

    /** How Spring AI's Anthropic model marks them: "signature" on reasoning, "data" when it is redacted. */
    private static boolean isReasoning(Generation generation) {
        Map<String, Object> metadata = generation.getOutput().getMetadata();
        return metadata.containsKey("signature") || metadata.containsKey("data");
    }

    @Override
    public String getName() {
        return "thinkingFilter";
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
