package com.kubemind.gitops;

import com.kubemind.cluster.ClusterClientFactory;
import com.kubemind.gitops.ManagementDto.ManualChanges;
import io.fabric8.kubernetes.api.model.ConfigMapBuilder;
import io.fabric8.kubernetes.api.model.GenericKubernetesResource;
import io.fabric8.kubernetes.api.model.GenericKubernetesResourceBuilder;
import io.fabric8.kubernetes.api.model.ObjectMeta;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.OwnerReferenceBuilder;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.apps.DeploymentBuilder;
import io.fabric8.kubernetes.api.model.apps.ReplicaSetBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.dsl.base.ResourceDefinitionContext;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * "Who manages this, and what happens to a change I make here?" — against the
 * objects Argo CD and Flux actually create, including the traps: Argo CD's
 * Helm-rendered objects look like plain Helm, pods carry no marker at all, and
 * the instance label means different things to Helm and Argo CD.
 */
@EnableKubernetesMockClient(crud = true)
class GitOpsServiceTest {

    KubernetesClient client; // injected by @EnableKubernetesMockClient

    private GitOpsService service;

    @BeforeEach
    void setUp() {
        var factory = mock(ClusterClientFactory.class);
        when(factory.getClient(0L)).thenReturn(client);
        service = new GitOpsService(factory);
    }

    // ── Argo CD ──────────────────────────────────────────────────────────────

    @Test
    void anArgoCdAppWithSelfHealRevertsManualChangesAndSaysWhereTheyBelong() {
        deployment("kubemind", "api", argoTracked("kubemind", "apps/Deployment:kubemind/api"));
        argoApp("argocd", "kubemind", Map.of(
            "destination", Map.of("namespace", "kubemind"),
            // Multi-source: the chart, plus a values-only ref — the chart is the source.
            "sources", List.of(
                Map.of("repoURL", "https://charts.example.com", "chart", "kubemind", "targetRevision", "0.5.1"),
                Map.of("repoURL", "https://gitlab.com/me/gitops.git", "targetRevision", "main", "ref", "values")),
            "syncPolicy", Map.of("automated", Map.of("selfHeal", true, "prune", true)),
            "ignoreDifferences", List.of(Map.of("group", "apps", "kind", "Deployment", "jsonPointers", List.of("/spec/replicas")))),
            Map.of("sync", Map.of("status", "OutOfSync"),
                "resources", List.of(Map.of("group", "apps", "kind", "Deployment", "namespace", "kubemind",
                    "name", "api", "status", "OutOfSync"))));
        client.configMaps().inNamespace("argocd").resource(new ConfigMapBuilder()
            .withNewMetadata().withName("argocd-cm").endMetadata()
            .addToData("url", "https://argocd.my.kubernetes/").build()).create();

        ManagementDto m = service.describe(0L, "Deployment", "kubemind", "api");

        assertThat(m.tool()).isEqualTo("ArgoCD");
        assertThat(m.ownerNamespace()).isEqualTo("argocd");
        assertThat(m.ownerName()).isEqualTo("kubemind");
        assertThat(m.via()).isNull();
        assertThat(m.source()).isEqualTo(new ManagementDto.Source("https://charts.example.com", null, "kubemind", "0.5.1"));
        assertThat(m.policy().autoSync()).isTrue();
        assertThat(m.policy().selfHeal()).isTrue();
        assertThat(m.policy().prune()).isTrue();
        assertThat(m.syncStatus()).isEqualTo("OutOfSync");
        assertThat(m.resourceStatus()).isEqualTo("OutOfSync");
        assertThat(m.ignoredFields()).containsExactly("/spec/replicas");
        assertThat(m.manualChanges()).isEqualTo(ManualChanges.REVERTED_AUTOMATICALLY);
        assertThat(m.consoleUrl()).isEqualTo("https://argocd.my.kubernetes/applications/argocd/kubemind");
    }

    @Test
    void withoutSelfHealAManualChangeSurvivesUntilTheNextSync() {
        deployment("kubemind", "api", argoTracked("kubemind", "apps/Deployment:kubemind/api"));
        argoApp("argocd", "kubemind", Map.of("destination", Map.of("namespace", "kubemind"),
            "source", Map.of("repoURL", "https://git.example.com/apps.git", "path", "kubemind", "targetRevision", "HEAD")),
            Map.of("sync", Map.of("status", "Synced")));

        ManagementDto m = service.describe(0L, "Deployment", "kubemind", "api");

        assertThat(m.policy().autoSync()).isFalse();
        assertThat(m.source().path()).isEqualTo("kubemind");
        assertThat(m.manualChanges()).isEqualTo(ManualChanges.OVERWRITTEN_ON_NEXT_SYNC);
        assertThat(m.consoleUrl()).isNull();
    }

    @Test
    void aPodIsAnsweredForThroughItsReplicaSetAndDeployment() {
        var deployment = deployment("web", "api", argoTracked("web", "apps/Deployment:web/api"));
        var rs = client.apps().replicaSets().inNamespace("web").resource(new ReplicaSetBuilder()
            .withMetadata(new ObjectMetaBuilder().withName("api-5d9f").withNamespace("web")
                .withOwnerReferences(new OwnerReferenceBuilder().withApiVersion("apps/v1").withKind("Deployment")
                    .withName("api").withUid(deployment.getMetadata().getUid()).withController(true).build())
                .build())
            .withNewSpec().withNewSelector().addToMatchLabels("app", "api").endSelector().endSpec()
            .build()).create();
        client.pods().inNamespace("web").resource(new PodBuilder()
            .withMetadata(new ObjectMetaBuilder().withName("api-5d9f-x2").withNamespace("web")
                .withOwnerReferences(new OwnerReferenceBuilder().withApiVersion("apps/v1").withKind("ReplicaSet")
                    .withName("api-5d9f").withUid(rs.getMetadata().getUid()).withController(true).build())
                .build())
            .build()).create();
        argoApp("argocd", "web", Map.of("destination", Map.of("namespace", "web"),
            "syncPolicy", Map.of("automated", Map.of("selfHeal", true))), Map.of());

        ManagementDto m = service.describe(0L, "Pod", "web", "api-5d9f-x2");

        assertThat(m.tool()).isEqualTo("ArgoCD");
        assertThat(m.via()).isEqualTo("Deployment/api");
        assertThat(m.manualChanges()).isEqualTo(ManualChanges.REVERTED_AUTOMATICALLY);
    }

    @Test
    void aTrackedObjectWhoseApplicationCannotBeReadStillSaysWhoManagesIt() {
        deployment("web", "api", argoTracked("web", "apps/Deployment:web/api"));

        ManagementDto m = service.describe(0L, "Deployment", "web", "api");

        assertThat(m.tool()).isEqualTo("ArgoCD");
        assertThat(m.ownerName()).isEqualTo("web");
        assertThat(m.policy()).isNull();
        assertThat(m.manualChanges()).isEqualTo(ManualChanges.UNKNOWN);
    }

    @Test
    void theInstanceLabelMeansArgoCdOnlyWhenSuchAnApplicationDeploysHere() {
        var helmChartLabels = Map.of("app.kubernetes.io/managed-by", "Helm", "app.kubernetes.io/instance", "web");
        deployment("web", "api", new ObjectMetaBuilder().withLabels(helmChartLabels).build());
        argoApp("argocd", "web", Map.of("destination", Map.of("namespace", "web")), Map.of());

        assertThat(service.describe(0L, "Deployment", "web", "api").tool()).isEqualTo("ArgoCD");
    }

    @Test
    void theInstanceLabelWithoutSuchAnApplicationIsJustHelmsOwn() {
        deployment("cache", "redis", new ObjectMetaBuilder()
            .withLabels(Map.of("app.kubernetes.io/managed-by", "Helm", "app.kubernetes.io/instance", "redis",
                "helm.sh/chart", "redis-19.0.1"))
            .withAnnotations(Map.of("meta.helm.sh/release-name", "redis", "meta.helm.sh/release-namespace", "cache"))
            .build());
        // An app of that name exists, but it deploys somewhere else.
        argoApp("argocd", "redis", Map.of("destination", Map.of("namespace", "other")), Map.of());

        ManagementDto m = service.describe(0L, "Deployment", "cache", "redis");

        assertThat(m.tool()).isEqualTo("Helm");
        assertThat(m.ownerName()).isEqualTo("redis");
        assertThat(m.source().chart()).isEqualTo("redis-19.0.1");
        assertThat(m.manualChanges()).isEqualTo(ManualChanges.OVERWRITTEN_ON_NEXT_UPGRADE);
    }

    // ── Flux ─────────────────────────────────────────────────────────────────

    @Test
    void aSuspendedFluxKustomizationKeepsManualChangesAndNamesItsRepo() {
        deployment("apps", "api", new ObjectMetaBuilder().withLabels(Map.of(
            "kustomize.toolkit.fluxcd.io/name", "apps", "kustomize.toolkit.fluxcd.io/namespace", "flux-system")).build());
        create("kustomize.toolkit.fluxcd.io/v1", "Kustomization", "kustomizations", "flux-system", "apps",
            Map.of("suspend", true, "interval", "10m", "path", "./apps", "prune", true,
                "sourceRef", Map.of("kind", "GitRepository", "name", "fleet")),
            Map.of("lastAppliedRevision", "main@sha1:abc", "conditions", List.of(Map.of("type", "Ready", "status", "True"))));
        create("source.toolkit.fluxcd.io/v1", "GitRepository", "gitrepositories", "flux-system", "fleet",
            Map.of("url", "https://github.com/me/fleet"), Map.of());

        ManagementDto m = service.describe(0L, "Deployment", "apps", "api");

        assertThat(m.tool()).isEqualTo("Flux");
        assertThat(m.ownerKind()).isEqualTo("Kustomization");
        assertThat(m.source()).isEqualTo(new ManagementDto.Source("https://github.com/me/fleet", "./apps", null, "main@sha1:abc"));
        assertThat(m.policy().suspended()).isTrue();
        assertThat(m.policy().interval()).isEqualTo("10m");
        assertThat(m.syncStatus()).isEqualTo("Ready");
        assertThat(m.manualChanges()).isEqualTo(ManualChanges.KEPT_WHILE_SUSPENDED);
    }

    @Test
    void aFluxHelmReleaseWithDriftDetectionRevertsManualChanges() {
        deployment("podinfo", "podinfo", new ObjectMetaBuilder()
            .withLabels(Map.of("helm.toolkit.fluxcd.io/name", "podinfo", "helm.toolkit.fluxcd.io/namespace", "flux-system"))
            .withAnnotations(Map.of("meta.helm.sh/release-name", "podinfo")).build());
        create("helm.toolkit.fluxcd.io/v2", "HelmRelease", "helmreleases", "flux-system", "podinfo",
            Map.of("interval", "5m", "driftDetection", Map.of("mode", "enabled"),
                "chart", Map.of("spec", Map.of("chart", "podinfo", "version", "6.x"))), Map.of());

        ManagementDto m = service.describe(0L, "Deployment", "podinfo", "podinfo");

        assertThat(m.tool()).isEqualTo("Flux");
        assertThat(m.ownerKind()).isEqualTo("HelmRelease");
        assertThat(m.source().chart()).isEqualTo("podinfo");
        assertThat(m.manualChanges()).isEqualTo(ManualChanges.REVERTED_AUTOMATICALLY);
    }

    // ── Unmanaged and errors ─────────────────────────────────────────────────

    @Test
    void anUnmanagedObjectKeepsWhatYouChange() {
        deployment("web", "api", new ObjectMetaBuilder().withLabels(Map.of("app", "api")).build());

        ManagementDto m = service.describe(0L, "Deployment", "web", "api");

        assertThat(m.tool()).isNull();
        assertThat(m.manualChanges()).isEqualTo(ManualChanges.KEPT);
    }

    @Test
    void aMissingObjectIs404AndAnUnknownKind400() {
        assertThatThrownBy(() -> service.describe(0L, "Deployment", "web", "ghost"))
            .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(404));
        assertThatThrownBy(() -> service.describe(0L, "Rollout", "web", "api"))
            .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
    }

    // ── Helm releases ────────────────────────────────────────────────────────

    @Test
    void aHelmReleaseThatAnArgoCdAppDeploysIsReportedAsArgoCds() {
        // The case behind this feature: kubemind's leftover Helm release, now Argo CD's.
        argoApp("argocd", "kubemind", Map.of("destination", Map.of("namespace", "kubemind"),
            "sources", List.of(Map.of("repoURL", "https://charts.example.com", "chart", "kubemind",
                "targetRevision", "0.5.1", "helm", Map.of("releaseName", "kubemind")))), Map.of());

        assertThat(service.describeHelmRelease(0L, "kubemind", "kubemind").tool()).isEqualTo("ArgoCD");
        assertThat(service.describeHelmRelease(0L, "kubemind", "something-else").tool()).isNull();
        assertThat(service.describeHelmRelease(0L, "other", "kubemind").tool()).isNull();
    }

    @Test
    void aHelmReleaseThatAFluxHelmReleaseOwnsIsReportedAsFluxs() {
        create("helm.toolkit.fluxcd.io/v2", "HelmRelease", "helmreleases", "flux-system", "podinfo",
            Map.of("targetNamespace", "apps", "releaseName", "podinfo"), Map.of());

        assertThat(service.describeHelmRelease(0L, "apps", "podinfo").tool()).isEqualTo("Flux");
    }

    // ── Fixtures ─────────────────────────────────────────────────────────────

    private io.fabric8.kubernetes.api.model.apps.Deployment deployment(String ns, String name, ObjectMeta markers) {
        return client.apps().deployments().inNamespace(ns).resource(new DeploymentBuilder()
            .withMetadata(new ObjectMetaBuilder(markers).withName(name).withNamespace(ns).build())
            .withNewSpec().withReplicas(1).withNewSelector().addToMatchLabels("app", name).endSelector()
                .withNewTemplate().withNewMetadata().addToLabels("app", name).endMetadata()
                .withNewSpec().addNewContainer().withName("c").withImage("nginx").endContainer().endSpec().endTemplate()
            .endSpec().build()).create();
    }

    private static ObjectMeta argoTracked(String app, String rest) {
        return new ObjectMetaBuilder()
            .withLabels(Map.of("app.kubernetes.io/managed-by", "Helm"))
            .withAnnotations(Map.of("argocd.argoproj.io/tracking-id", app + ":" + rest))
            .build();
    }

    private void argoApp(String ns, String name, Map<String, Object> spec, Map<String, Object> status) {
        create(GitOpsService.ARGO_APP_API, "Application", "applications", ns, name, spec, status);
    }

    private void create(String apiVersion, String kind, String plural, String ns, String name,
                        Map<String, Object> spec, Map<String, Object> status) {
        var context = new ResourceDefinitionContext.Builder()
            .withGroup(apiVersion.substring(0, apiVersion.indexOf('/')))
            .withVersion(apiVersion.substring(apiVersion.indexOf('/') + 1))
            .withKind(kind).withPlural(plural).withNamespaced(true).build();
        GenericKubernetesResource resource = new GenericKubernetesResourceBuilder()
            .withApiVersion(apiVersion).withKind(kind)
            .withNewMetadata().withName(name).withNamespace(ns).endMetadata()
            .addToAdditionalProperties("spec", spec)
            .addToAdditionalProperties("status", status)
            .build();
        client.genericKubernetesResources(context).inNamespace(ns).resource(resource).create();
    }
}
