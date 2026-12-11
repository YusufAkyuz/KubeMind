package com.kubemind.k8s;

import io.fabric8.kubernetes.api.model.ObjectMeta;

import java.util.Map;

/**
 * Which tool owns an object, read only from the labels and annotations that
 * tool stamps on it — cheap enough for every row of a list. The full picture
 * (sync policy, whether a manual change would be reverted) is
 * {@code gitops.GitOpsService}'s job.
 *
 * Order matters. Argo CD renders Helm charts with `helm template`, so the
 * objects it manages carry `app.kubernetes.io/managed-by: Helm` too, and an
 * object first installed by Helm then adopted by Argo CD keeps Helm's
 * `meta.helm.sh/*` annotations. Flux's helm-controller stamps those same
 * annotations. So Argo CD and Flux markers win, and plain Helm is only claimed
 * from the annotations `helm install/upgrade` itself writes.
 *
 * Argo CD's label tracking (`app.kubernetes.io/instance`) is deliberately not
 * read here: Helm charts set the very same label to the release name, and only
 * a lookup of the Application can tell the two apart.
 *
 * @param tool      {@link #ARGOCD}, {@link #FLUX} or {@link #HELM}
 * @param kind      the owning object: Application, Kustomization, HelmRelease, or Release (plain Helm)
 * @param namespace where that owner lives, when the marker says; null when it doesn't
 * @param name      the owner's name
 */
public record ManagedBy(String tool, String kind, String namespace, String name) {

    public static final String ARGOCD = "ArgoCD";
    public static final String FLUX = "Flux";
    public static final String HELM = "Helm";

    public static final String ARGO_TRACKING_ANNOTATION = "argocd.argoproj.io/tracking-id";

    public static ManagedBy fromMetadata(ObjectMeta meta) {
        if (meta == null) {
            return null;
        }
        Map<String, String> annotations = meta.getAnnotations() == null ? Map.of() : meta.getAnnotations();
        Map<String, String> labels = meta.getLabels() == null ? Map.of() : meta.getLabels();

        // "<app>:<group>/<kind>:<ns>/<name>"; with apps in any namespace the app
        // part is "<app-namespace>_<app>" (app names can't contain "_").
        String tracking = annotations.get(ARGO_TRACKING_ANNOTATION);
        if (present(tracking)) {
            String app = tracking.split(":", 2)[0];
            int sep = app.indexOf('_');
            return sep > 0
                ? new ManagedBy(ARGOCD, "Application", app.substring(0, sep), app.substring(sep + 1))
                : new ManagedBy(ARGOCD, "Application", null, app);
        }
        // Label tracking with a custom key (application.instanceLabelKey).
        String argoInstance = labels.get("argocd.argoproj.io/instance");
        if (present(argoInstance)) {
            return new ManagedBy(ARGOCD, "Application", null, argoInstance);
        }
        String kustomization = labels.get("kustomize.toolkit.fluxcd.io/name");
        if (present(kustomization)) {
            return new ManagedBy(FLUX, "Kustomization", labels.get("kustomize.toolkit.fluxcd.io/namespace"), kustomization);
        }
        String helmRelease = labels.get("helm.toolkit.fluxcd.io/name");
        if (present(helmRelease)) {
            return new ManagedBy(FLUX, "HelmRelease", labels.get("helm.toolkit.fluxcd.io/namespace"), helmRelease);
        }
        String release = annotations.get("meta.helm.sh/release-name");
        if (present(release)) {
            return new ManagedBy(HELM, "Release", annotations.get("meta.helm.sh/release-namespace"), release);
        }
        return null;
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank();
    }
}
