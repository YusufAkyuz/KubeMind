package com.kubemind.k8s;

import io.fabric8.kubernetes.api.model.ObjectMeta;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** What a list row can tell about its owner from the object's own markers alone. */
class ManagedByTest {

    @Test
    void argoCdAnnotationTracking() {
        assertThat(ManagedBy.fromMetadata(meta(Map.of(),
                Map.of("argocd.argoproj.io/tracking-id", "kubemind:apps/Deployment:kubemind/kubemind-kubemind-backend"))))
            .isEqualTo(new ManagedBy("ArgoCD", "Application", null, "kubemind"));
    }

    @Test
    void argoCdAppsInAnyNamespaceCarryTheAppNamespace() {
        assertThat(ManagedBy.fromMetadata(meta(Map.of(),
                Map.of("argocd.argoproj.io/tracking-id", "team-a_web:apps/Deployment:web/api"))))
            .isEqualTo(new ManagedBy("ArgoCD", "Application", "team-a", "web"));
    }

    @Test
    void argoCdBeatsTheHelmMarkersOfAChartItRendersOrAdopted() {
        // kubemind itself: installed with helm first, adopted by Argo CD later.
        var adopted = meta(
            Map.of("app.kubernetes.io/managed-by", "Helm", "app.kubernetes.io/instance", "kubemind"),
            Map.of("argocd.argoproj.io/tracking-id", "kubemind:apps/Deployment:kubemind/x",
                   "meta.helm.sh/release-name", "kubemind", "meta.helm.sh/release-namespace", "kubemind"));

        assertThat(ManagedBy.fromMetadata(adopted).tool()).isEqualTo("ArgoCD");
    }

    @Test
    void argoCdCustomInstanceLabel() {
        assertThat(ManagedBy.fromMetadata(meta(Map.of("argocd.argoproj.io/instance", "web"), Map.of())))
            .isEqualTo(new ManagedBy("ArgoCD", "Application", null, "web"));
    }

    @Test
    void fluxKustomizationAndHelmRelease() {
        assertThat(ManagedBy.fromMetadata(meta(Map.of(
                "kustomize.toolkit.fluxcd.io/name", "apps", "kustomize.toolkit.fluxcd.io/namespace", "flux-system"), Map.of())))
            .isEqualTo(new ManagedBy("Flux", "Kustomization", "flux-system", "apps"));
        // helm-controller also writes Helm's own annotations — Flux still wins.
        assertThat(ManagedBy.fromMetadata(meta(
                Map.of("helm.toolkit.fluxcd.io/name", "podinfo", "helm.toolkit.fluxcd.io/namespace", "flux-system"),
                Map.of("meta.helm.sh/release-name", "podinfo"))))
            .isEqualTo(new ManagedBy("Flux", "HelmRelease", "flux-system", "podinfo"));
    }

    @Test
    void plainHelmOnlyFromTheAnnotationsHelmItselfWrites() {
        assertThat(ManagedBy.fromMetadata(meta(Map.of("app.kubernetes.io/managed-by", "Helm"),
                Map.of("meta.helm.sh/release-name", "redis", "meta.helm.sh/release-namespace", "cache"))))
            .isEqualTo(new ManagedBy("Helm", "Release", "cache", "redis"));
    }

    @Test
    void theSharedInstanceLabelAloneClaimsNothing() {
        // Set by every Helm chart AND by Argo CD's default label tracking —
        // only an Application lookup can tell which (GitOpsService does).
        assertThat(ManagedBy.fromMetadata(meta(
            Map.of("app.kubernetes.io/managed-by", "Helm", "app.kubernetes.io/instance", "web"), Map.of()))).isNull();
    }

    @Test
    void unmarkedObjectsAreUnmanaged() {
        assertThat(ManagedBy.fromMetadata(meta(Map.of("app", "web"), Map.of()))).isNull();
        assertThat(ManagedBy.fromMetadata(new ObjectMeta())).isNull();
        assertThat(ManagedBy.fromMetadata(null)).isNull();
    }

    private static ObjectMeta meta(Map<String, String> labels, Map<String, String> annotations) {
        return new ObjectMetaBuilder().withName("x").withLabels(labels).withAnnotations(annotations).build();
    }
}
