package com.kubemind.ai;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RedactorTest {

    @Test
    void masksValueWhenEnvNameLooksSensitive() {
        assertThat(Redactor.redactEnvValue("DB_PASSWORD", "hunter2")).isEqualTo(Redactor.MASK);
        assertThat(Redactor.redactEnvValue("API_KEY", "abc123")).isEqualTo(Redactor.MASK);
        assertThat(Redactor.redactEnvValue("GITHUB_TOKEN", "ghp_xxx")).isEqualTo(Redactor.MASK);
        assertThat(Redactor.redactEnvValue("AWS_SECRET_ACCESS_KEY", "xyz")).isEqualTo(Redactor.MASK);
        assertThat(Redactor.redactEnvValue("SPRING_DATASOURCE_PASSWORD", "pg")).isEqualTo(Redactor.MASK);
    }

    @Test
    void keepsHarmlessEnvValues() {
        assertThat(Redactor.redactEnvValue("LOG_LEVEL", "debug")).isEqualTo("debug");
        assertThat(Redactor.redactEnvValue("REPLICAS", "3")).isEqualTo("3");
    }

    @Test
    void redactsInlineCredentialsInLogs() {
        assertThat(Redactor.redactText("connecting with password=hunter2 to db"))
            .doesNotContain("hunter2");
        assertThat(Redactor.redactText("Authorization: Bearer abc123def456ghi789"))
            .doesNotContain("abc123def456ghi789");
        assertThat(Redactor.redactText("token: sk-live-abcdef1234567890"))
            .doesNotContain("sk-live-abcdef1234567890");
    }

    @Test
    void redactsCredentialsWhoseNameIsTheTailOfALongerOne() {
        // To a plain word boundary "DB_PASSWORD" is a single word, so the
        // commonest way a credential shows up in a log line used to pass through.
        assertThat(Redactor.redactText("DB_PASSWORD=hunter2 started")).isEqualTo("DB_PASSWORD=[REDACTED] started");
        assertThat(Redactor.redactText("export GITHUB_TOKEN=ghp_abc123")).doesNotContain("ghp_abc123");
        assertThat(Redactor.redactText("spring.datasource.password=pg-pass")).doesNotContain("pg-pass");
        assertThat(Redactor.redactText("dbPassword: hunter2")).doesNotContain("hunter2");
        assertThat(Redactor.redactText("SECRET_KEY=django-insecure-x")).doesNotContain("django-insecure-x");
        assertThat(Redactor.redactText("starting with --api-token=abc123")).doesNotContain("abc123");
        assertThat(Redactor.redactText("GET /cb?access_token=abc123&state=1")).doesNotContain("abc123");
    }

    @Test
    void redactsJsonAndOtherQuotedForms() {
        assertThat(Redactor.redactText("{\"password\":\"hunter2\",\"user\":\"bob\"}"))
            .isEqualTo("{\"password\":\"[REDACTED]\",\"user\":\"bob\"}");
        assertThat(Redactor.redactText("{\"db_password\": \"hunter2\"}")).doesNotContain("hunter2");
        assertThat(Redactor.redactText("{'token': 'abc def'}")).doesNotContain("abc").doesNotContain("def");
        // A JSON document logged inside another one: its quotes arrive escaped.
        assertThat(Redactor.redactText("{\"msg\":\"body: {\\\"password\\\":\\\"hunter2\\\"}\"}"))
            .doesNotContain("hunter2");
    }

    @Test
    void aQuotedValueIsMaskedWholeAndKeepsItsQuotes() {
        assertThat(Redactor.redactText("password=\"correct horse battery\" user=bob"))
            .isEqualTo("password=\"[REDACTED]\" user=bob");
        assertThat(Redactor.redactText("token: 'a b c'")).isEqualTo("token: '[REDACTED]'");
    }

    @Test
    void keepsTheNameAndSeparatorAsWritten() {
        assertThat(Redactor.redactText("password: hunter2")).isEqualTo("password: [REDACTED]");
        assertThat(Redactor.redactText("PASSWORD = hunter2")).isEqualTo("PASSWORD = [REDACTED]");
    }

    @Test
    void leavesLookalikesAlone() {
        // Each of these carries the fact a diagnosis turns on.
        for (String line : new String[] {
            "MountVolume.SetUp failed for volume \"db-secret\" : secret \"db-creds\" not found",
            "Liveness probe failed: Get \"http://10.0.0.1:8080/oauth/token\": dial tcp 10.0.0.1:8080: connect: connection refused",
            "secretName: api-tls",
            "tokens: 15 remaining",
            "author: jane",
            "unauthorized: authentication required",
            "unable to load AWS credentials: NoCredentialProviders: no valid providers in chain",
            "couldn't find key DB_PASSWORD in Secret default/db-creds",
        }) {
            assertThat(Redactor.redactText(line)).isEqualTo(line);
        }
    }

    @Test
    void keepsAStatusReportedAboutACredential() {
        for (String line : new String[] {
            "fatal: invalid token: expired",
            "token: Expired, please log in again",
            "API key: missing",
            "auth: required.",
            "client secret: not found",
            "{\"msg\":\"refresh token: revoked \"}",
        }) {
            assertThat(Redactor.redactText(line)).isEqualTo(line);
        }
    }

    @Test
    void aStatusWordIsNoWayAroundTheMask() {
        assertThat(Redactor.redactText("password: expired-2024")).isEqualTo("password: [REDACTED]");
        assertThat(Redactor.redactText("password: invalid!x9")).isEqualTo("password: [REDACTED]");
        assertThat(Redactor.redactText("password: nothing")).isEqualTo("password: [REDACTED]");
        // An assignment or a quoted value is never prose.
        assertThat(Redactor.redactText("DB_PASSWORD=expired")).isEqualTo("DB_PASSWORD=[REDACTED]");
        assertThat(Redactor.redactText("{\"password\": \"expired\"}")).isEqualTo("{\"password\": \"[REDACTED]\"}");
        assertThat(Redactor.redactEnvValue("DB_PASSWORD", "expired")).isEqualTo(Redactor.MASK);
        // The next credential on the line is still found.
        assertThat(Redactor.redactText("token: expired, password: hunter2")).isEqualTo("token: expired, password: [REDACTED]");
    }

    @Test
    void aLongUnbrokenRunIsScannedOnce() {
        // 200k characters that could all be part of a name, and no credential
        // word to end it: quadratic matching here would take minutes.
        String blob = "a-b_c.".repeat(33_000) + " done";

        assertThat(org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
            java.time.Duration.ofSeconds(5), () -> Redactor.redactText(blob))).endsWith(" done");
    }

    @Test
    void aLongQuotedValueIsMaskedNotAStackOverflow() {
        // Each of these threw StackOverflowError while the value was matched by
        // an ordinary repeated group — and an Error is not a redaction.
        String plain = "{\"secret\":\"" + "x".repeat(200_000) + "\"} tail";
        String escapes = "{\"secret\":\"" + "a\\n".repeat(100_000) + "\"} tail";
        String unterminated = "password=\"" + "a\\n".repeat(100_000);

        assertThat(Redactor.redactText(plain)).isEqualTo("{\"secret\":\"[REDACTED]\"} tail");
        assertThat(Redactor.redactText(escapes)).isEqualTo("{\"secret\":\"[REDACTED]\"} tail");
        assertThat(Redactor.redactText(unterminated)).isEqualTo("password=[REDACTED]");
    }

    @Test
    void redactingTwiceChangesNothingMore() {
        // Context is redacted where it is collected and again where it is
        // stored; the second pass must not eat what the first one left.
        String once = Redactor.redactText(
            "DB_PASSWORD=hunter2 {\"token\":\"abc\",\"user\":\"bob\"} {\\\"secret\\\":\\\"x\\\"} Authorization: Bearer abc123def456ghi789");

        assertThat(once).contains("\"user\":\"bob\"").doesNotContain("hunter2").doesNotContain("abc");
        assertThat(Redactor.redactText(once)).isEqualTo(once);
    }

    @Test
    void redactsJwt() {
        String jwt = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.SflKxwRJSMeKKF2QT4fwpM";
        assertThat(Redactor.redactText("got token " + jwt)).doesNotContain(jwt);
    }

    @Test
    void redactsUrlUserinfo() {
        String redacted = Redactor.redactText("postgres://admin:s3cret@db.example.com:5432/app");
        assertThat(redacted).doesNotContain("s3cret");
        assertThat(redacted).contains("db.example.com");
    }

    @Test
    void redactsPemBlocks() {
        String pem = "-----BEGIN RSA PRIVATE KEY-----\nMIIEpAIBAAKCAQEA\n-----END RSA PRIVATE KEY-----";
        assertThat(Redactor.redactText("cert: " + pem)).doesNotContain("MIIEpAIBAAKCAQEA");
    }

    @Test
    void redactsLongBase64Blobs() {
        String blob = "YWRtaW46c3VwZXJzZWNyZXRwYXNzd29yZDEyMzQ1Njc4OTBhYmNkZWZnaGlqa2xtbm9w";
        assertThat(Redactor.redactText("data: " + blob)).doesNotContain(blob);
    }

    @Test
    void leavesNormalLogLinesAlone() {
        String line = "2026-07-02 10:00:01 INFO Starting server on port 8080";
        assertThat(Redactor.redactText(line)).isEqualTo(line);
    }

    @Test
    void handlesNullAndBlank() {
        assertThat(Redactor.redactText(null)).isNull();
        assertThat(Redactor.redactText("")).isEmpty();
        assertThat(Redactor.redactEnvValue("PASSWORD", null)).isNull();
    }
}
