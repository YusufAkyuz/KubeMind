package com.kubemind.ai;

import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Strips secrets and credential-like content before anything reaches the model.
 * Applied to BOTH env var values and log lines — even for the local Ollama model
 * (see CLAUDE.md "AI feature rules").
 *
 * Deliberately aggressive: a false positive costs a little context quality,
 * a false negative leaks a credential.
 */
public final class Redactor {

    public static final String MASK = "[REDACTED]";

    /** Env var NAMES that indicate the value is a credential. */
    private static final Pattern SENSITIVE_ENV_NAME = Pattern.compile(
        "(?i).*(password|passwd|secret|token|api[_-]?key|apikey|credential|auth|private[_-]?key|cert|access[_-]?key|client[_-]?secret|connection[_-]?string|dsn).*");

    /** The word a credential's name ends in: PASSWORD, DB_PASSWORD, spring.datasource.password. */
    private static final String CREDENTIAL_WORD =
        "(?:password|passwd|secret[_-]?key|secret|token|api[_-]?key|apikey|credential|authorization|auth"
        + "|access[_-]?key|client[_-]?secret)";

    /** What such a name is spelled with. "_" matters: to a plain \b, DB_PASSWORD is one word, not two. */
    private static final String NAME_CHAR = "[A-Za-z0-9_.-]";

    /**
     * {@code invalid token: expired} — a sentence about a credential, not one, and
     * often the whole diagnosis. Kept narrow: only these words, only after
     * ": " (an "=" is always an assignment), and only as the complete word, so
     * {@code password: expired-2024} is still masked. What slips through is a
     * credential that is literally one of these words.
     */
    private static final String NOT_A_STATUS_WORD =
        "(?!(?<=:[ \\t])(?:expired|invalid|missing|required|revoked|rejected|denied|unauthorized|forbidden|malformed"
        + "|not (?:found|valid|set|provided|allowed))[.,;)]?(?:\\s|$))";

    /**
     * A credential assigned in free text (logs, messages): the name and
     * separator are kept as written, only the value is masked.
     *
     * <p>The name may be the tail of a longer identifier, but nothing may follow
     * the credential word — {@code secretName: x} and {@code tokens: 15} name
     * something else. Two spellings of the key:
     * <ul>
     *   <li>bare — {@code password=x}, {@code DB_PASSWORD: x}, {@code --api-token=x};</li>
     *   <li>quoted, the way JSON and Python write it — {@code "password":"x"},
     *       also escaped ({@code \"password\":\"x\"}) as it appears when a JSON
     *       document is logged inside another. The colon has to touch the closing
     *       quote, which is what keeps the kubelet's
     *       {@code volume "db-secret" : secret "db-creds" not found} and Go's
     *       {@code Get "http://host/oauth/token": dial tcp} out of it.</li>
     * </ul>
     * A quoted value is taken whole, spaces included, and its quotes stay; an
     * unquoted one runs to the next whitespace, since a password may contain any
     * punctuation.
     */
    private static final Pattern INLINE_CREDENTIAL = Pattern.compile(
        "(?i)(?<key>"
        + "(?<quote>\\\\?[\"'])" + NAME_CHAR + "*" + CREDENTIAL_WORD + "\\k<quote>:\\s*"
        // Only from the start of an identifier: anchoring it there is also what
        // keeps a long unbroken run (a base64url blob) from being rescanned
        // from every one of its characters.
        + "|(?<!" + NAME_CHAR + ")" + NAME_CHAR + "*" + CREDENTIAL_WORD + "\\s*[:=]\\s*"
        + ")"
        + NOT_A_STATUS_WORD
        // Possessive (*+) on purpose: java.util.regex recurses once per turn of an
        // ordinary (a|b)* group, so a long quoted value — a blob under "secret" —
        // overflowed the stack instead of being masked.
        + "(?:(?<eq>\\\\\")[^\r\n]*?\\\\\""
        + "|(?<dq>\")(?:[^\"\\\\\r\n]|\\\\.)*+\""
        + "|(?<sq>')(?:[^'\\\\\r\n]|\\\\.)*+'"
        + "|\\S+)");

    /** Bearer / Basic authorization header values. */
    private static final Pattern AUTH_HEADER = Pattern.compile(
        "(?i)\\b(bearer|basic)\\s+[A-Za-z0-9+/._~=-]{8,}");

    /** JWTs: three dot-separated base64url segments. */
    private static final Pattern JWT = Pattern.compile(
        "\\beyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{4,}\\b");

    /** URLs with embedded userinfo credentials: scheme://user:pass@host */
    private static final Pattern URL_USERINFO = Pattern.compile(
        "(\\w+://)[^/@\\s:]+:[^/@\\s]+@");

    /** Long standalone base64-ish blobs (likely encoded secrets/certs). */
    private static final Pattern LONG_BASE64 = Pattern.compile(
        "\\b[A-Za-z0-9+/]{64,}={0,2}\\b");

    /** PEM blocks. */
    private static final Pattern PEM_BLOCK = Pattern.compile(
        "-----BEGIN [A-Z ]+-----.*?-----END [A-Z ]+-----", Pattern.DOTALL);

    private Redactor() {}

    /** Whether a name (an env var's, or any `name:`/`value:` pair's) says its value is a credential. */
    public static boolean isSensitiveName(String name) {
        return name != null && SENSITIVE_ENV_NAME.matcher(name).matches();
    }

    /** Returns the env value, or the mask if the env NAME looks credential-like. */
    public static String redactEnvValue(String name, String value) {
        if (name == null || value == null || value.isBlank()) return value;
        return isSensitiveName(name) ? MASK : redactText(value);
    }

    /**
     * Only the value goes. Keeping its quotes keeps JSON parseable, and makes a
     * second pass over already-redacted text a no-op: without them the next
     * pass read {@code "token":[REDACTED]}} as an unquoted value and took the
     * closing brace — or the rest of the object — with it.
     */
    private static String maskCredentialValue(MatchResult m) {
        String quote = "";
        for (String group : new String[] {"eq", "dq", "sq"}) {
            if (m.group(group) != null) quote = m.group(group);
        }
        return Matcher.quoteReplacement(m.group("key") + quote + MASK + quote);
    }

    /** Scrubs credential-looking content out of free text (log lines, messages). */
    public static String redactText(String text) {
        if (text == null || text.isBlank()) return text;
        String out = text;
        out = PEM_BLOCK.matcher(out).replaceAll(MASK);
        out = JWT.matcher(out).replaceAll(MASK);
        out = AUTH_HEADER.matcher(out).replaceAll(MASK);
        out = INLINE_CREDENTIAL.matcher(out).replaceAll(Redactor::maskCredentialValue);
        out = URL_USERINFO.matcher(out).replaceAll("$1" + MASK + "@");
        out = LONG_BASE64.matcher(out).replaceAll(MASK);
        return out;
    }
}
