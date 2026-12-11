package com.kubemind.k8s;

import com.kubemind.audit.AuditService;
import com.kubemind.cluster.ClusterClientFactory;
import io.fabric8.kubernetes.api.model.ConfigMapBuilder;
import io.fabric8.kubernetes.api.model.NamespaceBuilder;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@EnableKubernetesMockClient(crud = true)
class ResourceEditServiceTest {

    KubernetesClient client; // injected by @EnableKubernetesMockClient

    private AuditService auditService;
    private ResourceEditService service;

    @BeforeEach
    void setUp() {
        auditService = mock(AuditService.class);
        var factory = mock(ClusterClientFactory.class);
        when(factory.getClient(0L)).thenReturn(client);
        service = new ResourceEditService(factory, auditService, new com.kubemind.config.PrivilegedFeatures(true));
    }

    private void createConfigMap(String ns, String name, String value) {
        client.configMaps().inNamespace(ns).resource(new ConfigMapBuilder()
            .withNewMetadata().withName(name).withNamespace(ns).endMetadata()
            .addToData("key", value)
            .build()).create();
    }

    @Test
    void podIsNotEditable() {
        assertThat(ResourceEditService.EDITABLE_KINDS).doesNotContain("Pod");
        assertThatThrownBy(() -> service.getYaml(0L, "Pod", "default", "p1"))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("not supported");
    }

    @Test
    void getYamlReturns404ForMissingResource() {
        assertThatThrownBy(() -> service.getYaml(0L, "ConfigMap", "default", "ghost"))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("not found");
    }

    @Test
    void getYamlReturnsCurrentManifest() {
        createConfigMap("default", "app-config", "v1");

        String yaml = service.getYaml(0L, "ConfigMap", "default", "app-config");

        assertThat(yaml).contains("app-config").contains("v1");
    }

    private static final String PASSWORD_B64 = Base64.getEncoder().encodeToString("hunter2".getBytes());

    private void createSecret() {
        client.secrets().inNamespace("default").resource(new SecretBuilder()
            .withNewMetadata().withName("db-creds").withNamespace("default")
                // What `kubectl apply` leaves behind: the same values again, as JSON.
                .addToAnnotations("kubectl.kubernetes.io/last-applied-configuration",
                    "{\"data\":{\"password\":\"" + PASSWORD_B64 + "\"}}")
                .addToAnnotations("team", "payments")
            .endMetadata()
            .withType("Opaque")
            .addToData("password", PASSWORD_B64)
            .build()).create();
    }

    @Test
    void getYamlHidesASecretsValuesButNotItsShape() {
        createSecret();

        String yaml = service.getYaml(0L, "Secret", "default", "db-creds");

        // Base64 is an encoding, not protection: neither form may appear, from
        // the data or from kubectl's JSON copy of it.
        assertThat(yaml).doesNotContain(PASSWORD_B64).doesNotContain("hunter2");
        assertThat(yaml).contains("password: \"[REDACTED]\"");
        assertThat(yaml).contains("db-creds").contains("Opaque").contains("payments");
        // Looking is not revealing.
        verify(auditService, org.mockito.Mockito.never()).record(any(), any(), any(), any(), any(), any(Boolean.class), any());
    }

    @Test
    void revealYamlReturnsTheValuesAndIsAudited() {
        createSecret();

        String yaml = service.revealYaml("admin", 0L, "Secret", "default", "db-creds");

        assertThat(yaml).contains(PASSWORD_B64).doesNotContain("[REDACTED]");
        verify(auditService).record(eq("admin"), eq(0L), eq("REVEAL_SECRET"),
            eq("Secret/default/db-creds"), any(), eq(true), eq(null));
    }

    @Test
    void revealYamlAuditsAFailedAttemptToo() {
        assertThatThrownBy(() -> service.revealYaml("admin", 0L, "Secret", "default", "ghost"))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("not found");
        verify(auditService).record(eq("admin"), eq(0L), eq("REVEAL_SECRET"),
            eq("Secret/default/ghost"), any(), eq(false), anyString());
    }

    @Test
    void revealYamlIsOnlyForSecrets() {
        createConfigMap("default", "app-config", "v1");

        assertThatThrownBy(() -> service.revealYaml("admin", 0L, "ConfigMap", "default", "app-config"))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("nothing to reveal");
    }

    @Test
    void applyYamlRefusesASecretStillShowingTheMask() {
        createSecret();
        String asShown = service.getYaml(0L, "Secret", "default", "db-creds");

        assertThatThrownBy(() -> service.applyYaml("bob", 0L, "Secret", "default", "db-creds", asShown))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("[REDACTED]");

        assertThat(client.secrets().inNamespace("default").withName("db-creds").get().getData())
            .containsEntry("password", PASSWORD_B64);
        verify(auditService).record(eq("bob"), eq(0L), eq("EDIT_RESOURCE_YAML"),
            eq("Secret/default/db-creds"), any(), eq(false), anyString());
    }

    @Test
    void applyYamlAcceptsARevealedSecret() {
        createSecret();
        String revealed = service.revealYaml("admin", 0L, "Secret", "default", "db-creds");
        String rotated = revealed.replace(PASSWORD_B64, Base64.getEncoder().encodeToString("rotated".getBytes()));

        service.applyYaml("admin", 0L, "Secret", "default", "db-creds", rotated);

        assertThat(client.secrets().inNamespace("default").withName("db-creds").get().getData())
            .containsEntry("password", Base64.getEncoder().encodeToString("rotated".getBytes()));
    }

    @Test
    void theMaskIsOnlyRefusedInASecret() {
        createConfigMap("default", "app-config", "v1");
        String yaml = """
            apiVersion: v1
            kind: ConfigMap
            metadata:
              name: app-config
              namespace: default
            data:
              key: "log filter replaces matches with [REDACTED]"
            """;

        service.applyYaml("admin", 0L, "ConfigMap", "default", "app-config", yaml);

        assertThat(client.configMaps().inNamespace("default").withName("app-config").get().getData())
            .containsEntry("key", "log filter replaces matches with [REDACTED]");
    }

    @Test
    void applyYamlUpdatesAndAudits() {
        createConfigMap("default", "app-config", "v1");
        String yaml = """
            apiVersion: v1
            kind: ConfigMap
            metadata:
              name: app-config
              namespace: default
            data:
              key: v2
            """;

        service.applyYaml("admin", 0L, "ConfigMap", "default", "app-config", yaml);

        assertThat(client.configMaps().inNamespace("default").withName("app-config").get().getData())
            .containsEntry("key", "v2");
        verify(auditService).record(eq("admin"), eq(0L), eq("EDIT_RESOURCE_YAML"),
            eq("ConfigMap/default/app-config"), any(), eq(true), eq(null));
    }

    @Test
    void applyYamlRejectsKindChange() {
        createConfigMap("default", "app-config", "v1");
        String secretYaml = """
            apiVersion: v1
            kind: Secret
            metadata:
              name: app-config
              namespace: default
            """;

        assertThatThrownBy(() -> service.applyYaml("admin", 0L, "ConfigMap", "default", "app-config", secretYaml))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("kind");
        verify(auditService).record(eq("admin"), eq(0L), eq("EDIT_RESOURCE_YAML"),
            eq("ConfigMap/default/app-config"), any(), eq(false), anyString());
    }

    @Test
    void applyYamlRefusesALeftoverAiEditPlaceholder() {
        createConfigMap("default", "app-config", "the-real-credential");
        String yaml = """
            apiVersion: v1
            kind: ConfigMap
            metadata:
              name: app-config
              namespace: default
            data:
              key: __KUBEMIND_REDACTED_1__
            """;

        assertThatThrownBy(() -> service.applyYaml("admin", 0L, "ConfigMap", "default", "app-config", yaml))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("placeholder");

        // The value it stood for is still there — the placeholder didn't overwrite it.
        assertThat(client.configMaps().inNamespace("default").withName("app-config").get().getData())
            .containsEntry("key", "the-real-credential");
        verify(auditService).record(eq("admin"), eq(0L), eq("EDIT_RESOURCE_YAML"),
            eq("ConfigMap/default/app-config"), any(), eq(false), anyString());
    }

    @Test
    void applyYamlRejectsRename() {
        createConfigMap("default", "app-config", "v1");
        String yaml = """
            apiVersion: v1
            kind: ConfigMap
            metadata:
              name: renamed
              namespace: default
            """;

        assertThatThrownBy(() -> service.applyYaml("admin", 0L, "ConfigMap", "default", "app-config", yaml))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("metadata.name");
    }

    @Test
    void deleteRemovesResourceAndAudits() {
        createConfigMap("default", "app-config", "v1");

        service.delete("admin", 0L, "ConfigMap", "default", "app-config");

        assertThat(client.configMaps().inNamespace("default").withName("app-config").get()).isNull();
        verify(auditService).record(eq("admin"), eq(0L), eq("DELETE_RESOURCE"),
            eq("ConfigMap/default/app-config"), any(), eq(true), eq(null));
    }

    @Test
    void deleteReturns404ForMissingResource() {
        assertThatThrownBy(() -> service.delete("admin", 0L, "ConfigMap", "default", "ghost"))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("not found");
        verify(auditService).record(eq("admin"), eq(0L), eq("DELETE_RESOURCE"),
            eq("ConfigMap/default/ghost"), any(), eq(false), anyString());
    }

    @Test
    void deleteRejectsNonEditableKind() {
        assertThatThrownBy(() -> service.delete("admin", 0L, "Pod", "default", "p1"))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("not supported");
    }

    // ── Cluster-scoped (Namespace) ──────────────────────────────────────────────

    @Test
    void clusterScopedGetYamlReturnsCurrentManifest() {
        client.namespaces().resource(new NamespaceBuilder()
            .withNewMetadata().withName("team-a").addToLabels("env", "dev").endMetadata()
            .build()).create();

        String yaml = service.getYamlClusterScoped(0L, "Namespace", "team-a");

        assertThat(yaml).contains("team-a").contains("env");
    }

    @Test
    void clusterScopedGetYamlReturns404ForMissing() {
        assertThatThrownBy(() -> service.getYamlClusterScoped(0L, "Namespace", "ghost"))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("not found");
    }

    @Test
    void clusterScopedRejectsNonClusterScopedKind() {
        assertThatThrownBy(() -> service.getYamlClusterScoped(0L, "ConfigMap", "app-config"))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("not supported");
    }

    @Test
    void clusterScopedApplyYamlUpdatesAndAudits() {
        client.namespaces().resource(new NamespaceBuilder()
            .withNewMetadata().withName("team-a").endMetadata()
            .build()).create();
        String yaml = """
            apiVersion: v1
            kind: Namespace
            metadata:
              name: team-a
              labels:
                env: prod
            """;

        service.applyYamlClusterScoped("admin", 0L, "Namespace", "team-a", yaml);

        assertThat(client.namespaces().withName("team-a").get().getMetadata().getLabels())
            .containsEntry("env", "prod");
        verify(auditService).record(eq("admin"), eq(0L), eq("EDIT_RESOURCE_YAML"),
            eq("Namespace/team-a"), any(), eq(true), eq(null));
    }

    @Test
    void applyYamlRejectsDisallowedKindOutright() {
        String roleBinding = """
            apiVersion: rbac.authorization.k8s.io/v1
            kind: ClusterRoleBinding
            metadata:
              name: escalate
              namespace: default
            """;

        assertThatThrownBy(() -> service.applyYaml("admin", 0L, "ClusterRoleBinding", "default", "escalate", roleBinding))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("not supported");
    }
}
