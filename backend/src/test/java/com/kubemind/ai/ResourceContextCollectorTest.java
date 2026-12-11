package com.kubemind.ai;

import com.kubemind.cluster.ClusterClientFactory;
import com.kubemind.k8s.ResourceEditService;
import io.fabric8.kubernetes.api.model.ConfigMapBuilder;
import io.fabric8.kubernetes.api.model.PersistentVolumeBuilder;
import io.fabric8.kubernetes.api.model.PersistentVolumeClaimBuilder;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.fabric8.kubernetes.api.model.ServiceBuilder;
import io.fabric8.kubernetes.api.model.apps.DeploymentBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@EnableKubernetesMockClient(crud = true)
class ResourceContextCollectorTest {

    KubernetesClient client; // injected by @EnableKubernetesMockClient

    private ResourceContextCollector collector;

    @BeforeEach
    void setUp() {
        var factory = mock(ClusterClientFactory.class);
        when(factory.getClient(0L)).thenReturn(client);
        var editService = new ResourceEditService(factory, mock(com.kubemind.audit.AuditService.class), new com.kubemind.config.PrivilegedFeatures(true));
        collector = new ResourceContextCollector(factory, editService, new com.kubemind.gitops.GitOpsService(factory));
    }

    @Test
    void secretValuesNeverEnterTheContextEvenBase64Encoded() {
        String secretValue = "hunter2-super-secret";
        client.secrets().inNamespace("default").resource(new SecretBuilder()
            .withNewMetadata().withName("db-creds").withNamespace("default").endMetadata()
            .withType("Opaque")
            .addToData("password", Base64.getEncoder().encodeToString(secretValue.getBytes()))
            .build()).create();

        String context = collector.collect(0L, "Secret", "default", "db-creds");

        assertThat(context).doesNotContain(secretValue);
        // Not even the base64 form should leak.
        assertThat(context).doesNotContain(Base64.getEncoder().encodeToString(secretValue.getBytes()));
        assertThat(context).contains("password"); // key names are fine to include
        assertThat(context).contains("values withheld");
    }

    private void createDeploymentWithInlineCredential(String secretValue) {
        client.apps().deployments().inNamespace("default").resource(new DeploymentBuilder()
            .withNewMetadata().withName("api").withNamespace("default")
                // What `kubectl apply` leaves behind: a JSON copy of the whole manifest.
                .addToAnnotations("kubectl.kubernetes.io/last-applied-configuration",
                    "{\"env\":[{\"name\":\"DB_PASSWORD\",\"value\":\"" + secretValue + "\"}]}")
            .endMetadata()
            .withNewSpec()
                .withNewSelector().addToMatchLabels("app", "api").endSelector()
                .withNewTemplate()
                    .withNewMetadata().addToLabels("app", "api").endMetadata()
                    .withNewSpec()
                        .addNewContainer().withName("api").withImage("api:1")
                            .addNewEnv().withName("DB_PASSWORD").withValue(secretValue).endEnv()
                            .addNewEnv().withName("LOG_LEVEL").withValue("debug").endEnv()
                        .endContainer()
                        .addNewVolume().withName("tls").withNewSecret().withSecretName("api-tls").endSecret().endVolume()
                    .endSpec()
                .endTemplate()
            .endSpec()
            .build()).create();
    }

    @Test
    void workloadEnvCredentialsNeverEnterTheContext() {
        createDeploymentWithInlineCredential("hunter2-inline");

        String context = collector.collect(0L, "Deployment", "default", "api");

        // Neither from the pod template's env, nor from kubectl's JSON copy of it.
        assertThat(context).doesNotContain("hunter2-inline");
        // The variable's name is what a diagnosis needs; harmless neighbours stay readable.
        assertThat(context).contains("DB_PASSWORD").contains("LOG_LEVEL").contains("debug");
    }

    @Test
    void redactionLeavesTheManifestStructureIntact() {
        createDeploymentWithInlineCredential("hunter2-inline");

        String context = collector.collect(0L, "Deployment", "default", "api");

        // A reference to a Secret is not a credential, and "which secret does this
        // mount" is often the whole diagnosis.
        assertThat(context).contains("secret:\n          secretName: \"api-tls\"");
    }

    @Test
    void returnsNullForMissingResource() {
        assertThat(collector.collect(0L, "ConfigMap", "default", "ghost")).isNull();
    }

    @Test
    void nonSecretResourcesIncludeTheirManifest() {
        client.configMaps().inNamespace("default").resource(new ConfigMapBuilder()
            .withNewMetadata().withName("app-config").withNamespace("default").endMetadata()
            .addToData("greeting", "hello")
            .build()).create();

        String context = collector.collect(0L, "ConfigMap", "default", "app-config");

        assertThat(context).contains("app-config").contains("hello");
    }

    @Test
    void serviceWithNoMatchingPodsFlagsDeadEndTraffic() {
        client.services().inNamespace("default").resource(new ServiceBuilder()
            .withNewMetadata().withName("orphan-svc").withNamespace("default").endMetadata()
            .withNewSpec().addToSelector("app", "ghost").endSpec()
            .build()).create();

        String context = collector.collect(0L, "Service", "default", "orphan-svc");

        assertThat(context).contains("matching pods: 0").contains("nowhere to go");
    }

    @Test
    void serviceReportsReadyEndpointCount() {
        client.services().inNamespace("default").resource(new ServiceBuilder()
            .withNewMetadata().withName("web-svc").withNamespace("default").endMetadata()
            .withNewSpec().addToSelector("app", "web").endSpec()
            .build()).create();
        client.pods().inNamespace("default").resource(new PodBuilder()
            .withNewMetadata().withName("web-1").withNamespace("default").addToLabels("app", "web").endMetadata()
            .withNewStatus().addNewCondition().withType("Ready").withStatus("True").endCondition().endStatus()
            .build()).create();

        String context = collector.collect(0L, "Service", "default", "web-svc");

        assertThat(context).contains("matching pods: 1").contains("ready: 1");
    }

    @Test
    void pvcNotYetBoundReportsStorageClassOnly() {
        client.persistentVolumeClaims().inNamespace("default").resource(new PersistentVolumeClaimBuilder()
            .withNewMetadata().withName("data-pvc").withNamespace("default").endMetadata()
            .withNewSpec().withStorageClassName("standard").endSpec()
            .build()).create();

        String context = collector.collect(0L, "PersistentVolumeClaim", "default", "data-pvc");

        assertThat(context).contains("not yet bound").contains("standard");
    }

    @Test
    void pvcBoundToPvIncludesVolumeDetails() {
        client.persistentVolumes().resource(new PersistentVolumeBuilder()
            .withNewMetadata().withName("pv-1").endMetadata()
            .withNewSpec().withStorageClassName("standard").withPersistentVolumeReclaimPolicy("Retain").endSpec()
            .withNewStatus().withPhase("Bound").endStatus()
            .build()).create();
        client.persistentVolumeClaims().inNamespace("default").resource(new PersistentVolumeClaimBuilder()
            .withNewMetadata().withName("data-pvc").withNamespace("default").endMetadata()
            .withNewSpec().withVolumeName("pv-1").withStorageClassName("standard").endSpec()
            .build()).create();

        String context = collector.collect(0L, "PersistentVolumeClaim", "default", "data-pvc");

        assertThat(context).contains("pv-1").contains("Bound").contains("Retain");
    }

    /**
     * Without this the model's natural advice — edit or scale it with kubectl —
     * is wrong for anything Argo CD self-heals. The repo URL is redacted: one
     * with credentials in it is as much a secret as any env var.
     */
    @Test
    void tellsTheModelWhoManagesTheResourceWithoutLeakingRepoCredentials() {
        client.configMaps().inNamespace("web").resource(new ConfigMapBuilder()
            .withNewMetadata().withName("settings").withNamespace("web")
                .addToAnnotations("argocd.argoproj.io/tracking-id", "web:/ConfigMap:web/settings").endMetadata()
            .addToData("mode", "prod").build()).create();
        var appContext = new io.fabric8.kubernetes.client.dsl.base.ResourceDefinitionContext.Builder()
            .withGroup("argoproj.io").withVersion("v1alpha1").withKind("Application").withPlural("applications")
            .withNamespaced(true).build();
        client.genericKubernetesResources(appContext).inNamespace("argocd").resource(
            new io.fabric8.kubernetes.api.model.GenericKubernetesResourceBuilder()
                .withApiVersion("argoproj.io/v1alpha1").withKind("Application")
                .withNewMetadata().withName("web").withNamespace("argocd").endMetadata()
                .addToAdditionalProperties("spec", java.util.Map.of(
                    "destination", java.util.Map.of("namespace", "web"),
                    "source", java.util.Map.of("repoURL", "https://deploy:s3cr3t-token@git.example.com/apps.git",
                        "path", "web", "targetRevision", "main"),
                    "syncPolicy", java.util.Map.of("automated", java.util.Map.of("selfHeal", true))))
                .build()).create();

        String context = collector.collect(0L, "ConfigMap", "web", "settings");

        assertThat(context)
            .contains("=== MANAGED BY ===")
            .contains("Argo CD Application argocd/web")
            .contains("path web @ main")
            .contains("reverted automatically by Argo CD")
            .doesNotContain("s3cr3t-token");
    }

    @Test
    void saysNothingAboutManagementForAnUnmanagedResource() {
        client.configMaps().inNamespace("web").resource(new ConfigMapBuilder()
            .withNewMetadata().withName("plain").withNamespace("web").endMetadata()
            .addToData("a", "b").build()).create();

        assertThat(collector.collect(0L, "ConfigMap", "web", "plain")).doesNotContain("MANAGED BY");
    }
}
