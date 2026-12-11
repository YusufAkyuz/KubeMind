package com.kubemind.ai;

import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.io.IOException;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A failed model call, in words someone can act on.
 *
 * <p>The provider's own error text never goes to the browser: it can quote the
 * request back, and a 401 from OpenAI quotes part of the key. It is for the
 * server log, redacted ({@link #forLog}).
 *
 * @param status what KubeMind answers with. Never the provider's own code — its
 *               401 is about our key, and would log the user out of KubeMind.
 */
record AiFailure(HttpStatus status, String message) {

    /**
     * Where Spring AI puts the status when there is no typed exception to ask:
     * "HTTP 429 - …" from a blocking call, "Response exception, Status: [429 …"
     * from a stream. Anchored, so a number in the provider's text isn't read as one.
     */
    private static final Pattern STATUS_IN_MESSAGE =
        Pattern.compile("^(?:HTTP |\\[?Response exception, Status: \\[)(\\d{3})\\b");

    static AiFailure of(Throwable cause, AiProvider provider) {
        boolean ollama = provider.kind() == AiProvider.Kind.OLLAMA;
        boolean timedOut = false;
        boolean unreachable = false;
        Integer code = null;
        for (Throwable t = cause; t != null; t = t.getCause()) {
            if (t instanceof InterruptedException || t instanceof TimeoutException
                || t instanceof java.net.SocketTimeoutException) timedOut = true;
            if (t instanceof ResourceAccessException || t instanceof WebClientRequestException
                || t instanceof IOException) unreachable = true;
            if (code == null) code = statusOf(t);
        }

        if (code != null) return forStatus(code, provider, ollama);
        if (timedOut) {
            return new AiFailure(HttpStatus.GATEWAY_TIMEOUT,
                "The response took too long and was interrupted. Try a shorter question, or ask again.");
        }
        if (ollama) {
            return new AiFailure(HttpStatus.SERVICE_UNAVAILABLE, "The AI service is unavailable. Is Ollama running?");
        }
        if (unreachable) {
            return new AiFailure(HttpStatus.SERVICE_UNAVAILABLE, "Can't reach "
                + (provider.label().equals(provider.host()) ? "" : provider.label() + " at ")
                + provider.host() + ". Check that KubeMind is allowed to connect out to it.");
        }
        return new AiFailure(HttpStatus.BAD_GATEWAY,
            provider.label() + " returned something KubeMind couldn't read. The server log has the details.");
    }

    private static AiFailure forStatus(int code, AiProvider provider, boolean ollama) {
        String name = provider.label();
        if (code == 404) {
            return new AiFailure(HttpStatus.SERVICE_UNAVAILABLE, ollama
                ? "Ollama doesn't have the model " + provider.model() + ". Run: ollama pull " + provider.model()
                : name + " doesn't know the model " + provider.model()
                    + ", or this key can't use it. Check the model and address in the AI settings.");
        }
        if (code == 401 || code == 403) {
            return new AiFailure(HttpStatus.SERVICE_UNAVAILABLE,
                name + " refused the API key. Check the key in the AI settings, and what it is allowed to use.");
        }
        if (code == 402 || code == 429) {
            return new AiFailure(HttpStatus.SERVICE_UNAVAILABLE,
                name + "'s rate limit or credit is used up. Wait a moment and try again, or check the account.");
        }
        if (code == 413) {
            return new AiFailure(HttpStatus.BAD_GATEWAY, "This is too much text for " + name + " to take at once.");
        }
        if (code >= 500) {
            return new AiFailure(HttpStatus.SERVICE_UNAVAILABLE,
                name + " is having problems right now (HTTP " + code + "). Try again shortly.");
        }
        return new AiFailure(HttpStatus.BAD_GATEWAY,
            name + " rejected the request (HTTP " + code + "). The server log has the reason.");
    }

    /** For the server log only: the provider's text, scrubbed and kept short. */
    static String forLog(Throwable cause) {
        String text = cause instanceof WebClientResponseException e
            ? e.getMessage() + " " + e.getResponseBodyAsString() : String.valueOf(cause.getMessage());
        String clean = Redactor.redactText(text);
        return clean.length() <= 500 ? clean : clean.substring(0, 500) + "…";
    }

    private static Integer statusOf(Throwable t) {
        if (t instanceof WebClientResponseException e) return e.getStatusCode().value();
        if (t instanceof RestClientResponseException e) return e.getStatusCode().value();
        if (t.getMessage() == null) return null;
        if (!(t instanceof NonTransientAiException || t instanceof TransientAiException
            || t.getClass() == RuntimeException.class)) return null;
        Matcher m = STATUS_IN_MESSAGE.matcher(t.getMessage());
        return m.find() ? Integer.valueOf(m.group(1)) : null;
    }
}
