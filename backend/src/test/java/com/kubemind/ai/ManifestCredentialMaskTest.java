package com.kubemind.ai;

import com.kubemind.ai.ManifestCredentialMask.Masked;
import com.kubemind.ai.ManifestCredentialMask.UnmaskableManifestException;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ManifestCredentialMaskTest {

    private static final String DEPLOYMENT = """
        ---
        apiVersion: apps/v1
        kind: Deployment
        metadata:
          name: api
          namespace: default
        spec:
          replicas: 2
          template:
            spec:
              containers:
              - name: api
                image: registry.example.com/api:1.4
                env:
                - name: DB_PASSWORD
                  value: hunter2
                - name: LOG_LEVEL
                  value: debug
                - name: API_TOKEN
                  valueFrom:
                    secretKeyRef:
                      name: api-creds
                      key: token
              volumes:
              - name: tls
                secret:
                  secretName: api-tls
        """;

    @Test
    void hidesAnInlineEnvCredentialAndNothingAroundIt() {
        Masked masked = ManifestCredentialMask.mask(DEPLOYMENT);

        assertThat(masked.yaml()).doesNotContain("hunter2");
        assertThat(masked.originals()).containsValue("hunter2").hasSize(1);
        // Exactly one token changed: the rest is the user's text, byte for byte.
        assertThat(masked.yaml()).isEqualTo(DEPLOYMENT.replace("value: hunter2", "value: __KUBEMIND_REDACTED_1__"));
    }

    @Test
    void aManifestValueIsHiddenEvenWhenItIsAWordLogsMayKeep() {
        // Outside data:/stringData: and env, so only the line check can catch it.
        assertThat(ManifestCredentialMask.redactForReading("kind: Database\nspec:\n  password: expired\n"))
            .isEqualTo("kind: Database\nspec:\n  password: " + Redactor.MASK + "\n");
    }

    @Test
    void referencesToSecretsAreNotCredentials() {
        String yaml = ManifestCredentialMask.mask(DEPLOYMENT).yaml();

        // The text-only Redactor reads "secret:" + next line as an assignment and masks "secretName:".
        assertThat(yaml).contains("secret:\n          secretName: api-tls");
        assertThat(yaml).contains("name: api-creds").contains("key: token").contains("value: debug");
    }

    @Test
    void theMaskedManifestIsStillTheSameYamlShape() {
        Masked masked = ManifestCredentialMask.mask(DEPLOYMENT);

        Map<String, Object> before = new Yaml().load(DEPLOYMENT);
        Map<String, Object> after = new Yaml().load(masked.yaml());
        Map<String, Object> restored = new Yaml().load(masked.restore(masked.yaml()));

        assertThat(after.keySet()).isEqualTo(before.keySet());
        assertThat(restored).isEqualTo(before);
        assertThat(masked.restore(masked.yaml())).isEqualTo(DEPLOYMENT);
    }

    @Test
    void everyValueOfASecretIsHiddenWhateverItsKeyIsCalled() {
        String secret = """
            apiVersion: v1
            kind: Secret
            metadata:
              name: db
            type: Opaque
            data:
              password: aHVudGVyMg==
              endpoint: ZGIuaW50ZXJuYWw=
              pin: 123456
            stringData:
              note: plain-and-short
            """;

        Masked masked = ManifestCredentialMask.mask(secret);

        assertThat(masked.yaml())
            .doesNotContain("aHVudGVyMg==")
            // A harmless-sounding key and a short value: nothing a pattern would catch.
            .doesNotContain("ZGIuaW50ZXJuYWw=")
            .doesNotContain("123456")
            .doesNotContain("plain-and-short")
            .contains("name: db").contains("type: Opaque")
            .contains("password: ").contains("endpoint: ");
        assertThat(masked.originals()).hasSize(4);
        assertThat(masked.restore(masked.yaml())).isEqualTo(secret);
    }

    @Test
    void aBlockScalarIsHiddenWholeAndComesBackIntact() {
        String secret = """
            apiVersion: v1
            kind: Secret
            metadata:
              name: tls
            stringData:
              tls.key: |
                -----BEGIN PRIVATE KEY-----
                MIIEvQIBADANBgkqhkiG9w0BAQEFAASC
                -----END PRIVATE KEY-----
              ca.crt: short
            type: kubernetes.io/tls
            """;

        Masked masked = ManifestCredentialMask.mask(secret);

        assertThat(masked.yaml()).doesNotContain("PRIVATE KEY").doesNotContain("MIIEvQIBADANBgkqhkiG9w0BAQEFAASC");
        // The key after the block must still be on its own line.
        assertThat(masked.yaml()).contains("tls.key: __KUBEMIND_REDACTED_1__\n  ca.crt: __KUBEMIND_REDACTED_2__\ntype:");
        assertThat(masked.restore(masked.yaml())).isEqualTo(secret);
    }

    @Test
    void hidesKubectlsJsonCopyOfTheManifest() {
        String yaml = """
            apiVersion: v1
            kind: ConfigMap
            metadata:
              name: app
              annotations:
                kubectl.kubernetes.io/last-applied-configuration: '{"env":[{"name":"DB_PASSWORD","value":"hunter2"}]}'
            data:
              greeting: hello
            """;

        Masked masked = ManifestCredentialMask.mask(yaml);

        assertThat(masked.yaml()).doesNotContain("hunter2").contains("greeting: hello");
        assertThat(masked.restore(masked.yaml())).isEqualTo(yaml);
    }

    @Test
    void hidesWhatRedactorWouldHideInALogLine() {
        String yaml = """
            apiVersion: v1
            kind: ConfigMap
            metadata:
              name: app
            data:
              password: hunter2
              database-url: postgres://app:s3cr3t@db.internal:5432/app
              pin-as-number: 42
              greeting: hello
            """;

        Masked masked = ManifestCredentialMask.mask(yaml);

        assertThat(masked.yaml()).doesNotContain("hunter2").doesNotContain("s3cr3t");
        assertThat(masked.yaml()).contains("pin-as-number: 42").contains("greeting: hello");
        assertThat(masked.restore(masked.yaml())).isEqualTo(yaml);
    }

    @Test
    void configMapKeysAreReadLikeEnvVarNames() {
        String yaml = """
            apiVersion: v1
            kind: ConfigMap
            metadata:
              name: app-env
            data:
              DB_PASSWORD: hunter2
              LOG_LEVEL: debug
            """;

        Masked masked = ManifestCredentialMask.mask(yaml);

        // "DB_PASSWORD: hunter2" is not something Redactor's log patterns catch:
        // the underscore keeps "PASSWORD" from standing as a word of its own.
        assertThat(masked.yaml()).isEqualTo(yaml.replace("hunter2", "__KUBEMIND_REDACTED_1__"));
    }

    @Test
    void switchesAndImageReferencesAreNotCredentials() {
        String yaml = """
            apiVersion: v1
            kind: Pod
            metadata:
              name: auth
            spec:
              automountServiceAccountToken: false
              containers:
              - name: auth
                image: registry.example.com/platform/auth:1.2
            """;

        // Both read like "<credential word>: value" to a text pattern.
        assertThat(ManifestCredentialMask.mask(yaml).yaml()).isEqualTo(yaml);
    }

    @Test
    void aNumericValueUnderACredentialKeyIsStillACredential() {
        Masked masked = ManifestCredentialMask.mask("data:\n  password: 123456\n  enabled: true\n");

        assertThat(masked.yaml()).isEqualTo("data:\n  password: __KUBEMIND_REDACTED_1__\n  enabled: true\n");
    }

    @Test
    void hidesACredentialInAComment() {
        String yaml = """
            kind: ConfigMap
            metadata:
              name: app # the app's config
            data:
              greeting: hello
              # password: hunter2
            """;

        Masked masked = ManifestCredentialMask.mask(yaml);

        assertThat(masked.yaml()).doesNotContain("hunter2").contains("# the app's config");
        assertThat(masked.restore(masked.yaml())).isEqualTo(yaml);
    }

    @Test
    void offsetsSurviveCharactersOutsideTheBasicPlane() {
        // SnakeYAML counts code points, Java counts UTF-16 units: an emoji before
        // the credential shifts one against the other.
        String yaml = "metadata:\n  annotations:\n    note: \"shipped 🚀🚀\"\ndata:\n  password: hunter2\n";

        Masked masked = ManifestCredentialMask.mask(yaml);

        assertThat(masked.yaml()).isEqualTo(yaml.replace("hunter2", "__KUBEMIND_REDACTED_1__"));
    }

    @Test
    void handlesWindowsLineEndingsAndSeveralDocuments() {
        String yaml = "kind: Secret\r\ndata:\r\n  a: Zm9v\r\n---\r\nkind: ConfigMap\r\ndata:\r\n  a: Zm9v\r\n";

        Masked masked = ManifestCredentialMask.mask(yaml);

        // Only the Secret's copy: the same text in a ConfigMap is just data.
        assertThat(masked.yaml())
            .isEqualTo("kind: Secret\r\ndata:\r\n  a: __KUBEMIND_REDACTED_1__\r\n---\r\nkind: ConfigMap\r\ndata:\r\n  a: Zm9v\r\n");
    }

    @Test
    void aManifestWithNothingToHideIsReturnedUntouched() {
        String yaml = "kind: ConfigMap\ndata:\n  greeting: hello\n";

        Masked masked = ManifestCredentialMask.mask(yaml);

        assertThat(masked.yaml()).isEqualTo(yaml);
        assertThat(masked.originals()).isEmpty();
    }

    @Test
    void restorePutsValuesBackWhereverTheModelMovedThem() {
        Masked masked = ManifestCredentialMask.mask(DEPLOYMENT);

        // Reordered, re-indented, and with the tenth placeholder's prefix nearby.
        String fromModel = "env:\n  - value: __KUBEMIND_REDACTED_1__\n    name: DB_PASSWORD\n  - x: __KUBEMIND_REDACTED_10__\n";

        assertThat(masked.restore(fromModel))
            .isEqualTo("env:\n  - value: hunter2\n    name: DB_PASSWORD\n  - x: __KUBEMIND_REDACTED_10__\n");
    }

    @Test
    void refusesYamlItCannotParseWithoutQuotingIt() {
        String broken = "kind: Secret\ndata:\n  password: aHVudGVyMg==\n   oops: [unclosed\n";

        assertThatThrownBy(() -> ManifestCredentialMask.mask(broken))
            .isInstanceOf(UnmaskableManifestException.class)
            .hasMessageContaining("doesn't parse")
            .hasMessageContaining("line ")
            // SnakeYAML's own message quotes the source line it choked on.
            .hasMessageNotContaining("aHVudGVyMg==")
            .hasMessageNotContaining("unclosed");
    }

    @Test
    void refusesAnchorsRatherThanGuessWhatTheyCover() {
        String yaml = "data:\n  password: &pw hunter2\n  again: *pw\n";

        assertThatThrownBy(() -> ManifestCredentialMask.mask(yaml))
            .isInstanceOf(UnmaskableManifestException.class)
            .hasMessageContaining("anchors");
    }

    @Test
    void refusesAManifestStillCarryingAnEarlierPlaceholder() {
        String yaml = "data:\n  password: __KUBEMIND_REDACTED_1__\n  token: fresh-credential\n";

        // Numbering would restart at 1 and restore() would write the new
        // credential into the old field as well.
        assertThatThrownBy(() -> ManifestCredentialMask.mask(yaml))
            .isInstanceOf(UnmaskableManifestException.class)
            .hasMessageContaining("placeholder");
    }

    @Test
    void readingModeUsesThePlainMaskAndKeepsStructure() {
        String redacted = ManifestCredentialMask.redactForReading(DEPLOYMENT);

        assertThat(redacted).doesNotContain("hunter2").doesNotContain("__KUBEMIND_REDACTED_");
        assertThat(redacted).contains("value: " + Redactor.MASK).contains("secretName: api-tls");
    }

    @Test
    void readingModeFallsBackToTextRedactionForUnparseableInput() {
        String broken = "kind: ConfigMap\ndata:\n  password: hunter2\n   oops: [unclosed\n";

        String redacted = ManifestCredentialMask.redactForReading(broken);

        assertThat(redacted).doesNotContain("hunter2").contains(Redactor.MASK);
    }

    @Test
    void readingModePassesBlankInputThrough() {
        assertThat(ManifestCredentialMask.redactForReading(null)).isNull();
        assertThat(ManifestCredentialMask.redactForReading("  ")).isEqualTo("  ");
    }
}
