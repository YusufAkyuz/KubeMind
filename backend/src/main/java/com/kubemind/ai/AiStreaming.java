package com.kubemind.ai;

import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/** Shared chunk-writing helper for the streaming AI endpoints (chat, draft, analyze, edit). */
final class AiStreaming {

    private AiStreaming() {}

    static void writeChunk(OutputStream out, String token) {
        if (token == null || token.isEmpty()) return;
        try {
            out.write(token.getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (Exception e) {
            throw new UncheckedIOException(new java.io.IOException(e));
        }
    }

    /**
     * Writes a user-facing fallback message after the model call failed — see
     * {@link AiFailure} for what it says. Never throws: if the connection is
     * already gone, writing the fallback fails too, and letting that escape would
     * hit Spring's generic exception handler after the response is already
     * committed to a non-JSON content type — producing a second, more confusing
     * error on top of the first.
     */
    static void writeFallbackSafely(OutputStream out, Throwable cause, AiProvider provider) {
        try {
            writeChunk(out, "\n\n[" + AiFailure.of(cause, provider).message() + "]");
        } catch (Exception writeFailure) {
            // Nothing more we can do — the client is already gone.
        }
    }
}
