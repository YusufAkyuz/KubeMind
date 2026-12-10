package com.kubemind.ai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.model.anthropic.autoconfigure.AnthropicChatProperties;
import org.springframework.ai.model.anthropic.autoconfigure.AnthropicConnectionProperties;
import org.springframework.ai.model.openai.autoconfigure.OpenAiChatProperties;
import org.springframework.ai.model.openai.autoconfigure.OpenAiConnectionProperties;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.net.URI;

/**
 * Wires {@link AiProvider} into Spring AI's own auto-configuration, which is
 * switched by {@code spring.ai.model.*} in application.yml.
 */
@Configuration
public class AiProviderConfig {

    private static final Logger log = LoggerFactory.getLogger(AiProviderConfig.class);

    /**
     * Room for a full manifest plus the model's reasoning, which counts against
     * the same limit. Spring AI's default of 500 cuts an edited Deployment off
     * halfway, and half a manifest looks like an edit.
     */
    static final int ANTHROPIC_MAX_TOKENS = 16_000;

    /**
     * Validates before any bean is built. Left to the bean below, a typo in the
     * provider name would surface first as "no bean of type ChatModel".
     */
    @Bean
    static BeanFactoryPostProcessor aiProviderCheck(Environment env) {
        return beanFactory -> AiProvider.from(env);
    }

    @Bean
    AiProvider aiProvider(Environment env) {
        AiProvider provider = AiProvider.from(env);
        log.info("AI provider: {} (model {}, host {}). Redacted cluster context, chat messages and logs are sent "
            + "there; embeddings stay on Ollama.", provider.label(), provider.model(), provider.host());
        return provider;
    }

    /**
     * Spring AI's defaults, corrected for what the hosted APIs accept. Done in
     * code because a property can't express "don't send this": an empty value in
     * application.yml leaves the library's default temperature in place, and
     * current Claude and OpenAI reasoning models answer that with a 400.
     */
    @Bean
    static BeanPostProcessor aiProviderProperties(Environment env) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (bean instanceof OpenAiConnectionProperties openai) {
                    AiProvider provider = AiProvider.from(env);
                    openai.setBaseUrl(provider.baseUrl());
                    // The client insists on a value; a keyless server ignores it.
                    openai.setApiKey(provider.apiKey().isEmpty() ? "none" : provider.apiKey());
                } else if (bean instanceof OpenAiChatProperties openai) {
                    AiProvider provider = AiProvider.from(env);
                    openai.setCompletionsPath(openAiPath(provider.baseUrl()));
                    openai.getOptions().setModel(provider.model());
                    openai.getOptions().setTemperature(null);
                } else if (bean instanceof AnthropicConnectionProperties anthropic) {
                    AiProvider provider = AiProvider.from(env);
                    anthropic.setBaseUrl(provider.baseUrl().replaceAll("/v1$", ""));
                    anthropic.setApiKey(provider.apiKey());
                } else if (bean instanceof AnthropicChatProperties anthropic) {
                    AiProvider provider = AiProvider.from(env);
                    anthropic.getOptions().setModel(provider.model());
                    anthropic.getOptions().setTemperature(null);
                    anthropic.getOptions().setMaxTokens(ANTHROPIC_MAX_TOKENS);
                }
                return bean;
            }
        };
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
}
