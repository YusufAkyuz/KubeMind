package com.kubemind.gitops;

import com.kubemind.cluster.ClusterClientFactory;
import com.kubemind.gitops.ManagementDto.ManualChanges;
import com.kubemind.gitops.ManagementDto.Policy;
import com.kubemind.gitops.ManagementDto.Source;
import com.kubemind.k8s.ManagedBy;
import com.kubemind.k8s.ManifestValidation;
import io.fabric8.kubernetes.api.model.ConfigMap;
import io.fabric8.kubernetes.api.model.GenericKubernetesResource;
import io.fabric8.kubernetes.api.model.ObjectMeta;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.dsl.base.ResourceDefinitionContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Answers "who manages this, and what happens to a change I make here?" —
 * read live from the cluster every time (never mirrored into Postgres), and
 * read-only: KubeMind warns, it doesn't block. Whether a write is allowed stays
 * the cluster's decision (see ClusterAccessService).
 *
 * A resource's own labels say which tool owns it (see {@link ManagedBy}); a
 * pod or ReplicaSet carries no marker, so the controller owner chain is
 * followed up to the object that does. The owner object itself — an Argo CD
 * Application, a Flux Kustomization or HelmRelease — then says whether a
 * manual change is undone, and where the change should be made instead.
 * Reading those needs permissions a kubeconfig may not have; without them the
 * answer degrades to "managed by X, policy unknown" rather than failing.
 */
@Service
public class GitOpsService {

    private static final Logger log = LoggerFactory.getLogger(GitOpsService.class);

    static final String ARGO_APP_API = "argoproj.io/v1alpha1";
    private static final List<String> FLUX_KUSTOMIZATION_APIS =
        List.of("kustomize.toolkit.fluxcd.io/v1", "kustomize.toolkit.fluxcd.io/v1beta2");
    private static final List<String> FLUX_HELMRELEASE_APIS =
        List.of("helm.toolkit.fluxcd.io/v2", "helm.toolkit.fluxcd.io/v2beta2", "helm.toolkit.fluxcd.io/v2beta1");
    private static final List<String> FLUX_SOURCE_APIS =
        List.of("source.toolkit.fluxcd.io/v1", "source.toolkit.fluxcd.io/v1beta2");
    // Pod → ReplicaSet → Deployment is two hops; anything deeper is unusual.
    private static final int MAX_OWNER_HOPS = 4;

    private final ClusterClientFactory clientFactory;

    public GitOpsService(ClusterClientFactory clientFactory) {
        this.clientFactory = clientFactory;
    }

    public ManagementDto describe(long clusterId, String kind, String namespace, String name) {
        String apiVersion = ManifestValidation.knownApiVersion(kind);
        if (apiVersion == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Kind '" + kind + "' is not supported here");
        }
        KubernetesClient client = clientFactory.getClient(clusterId);
        GenericKubernetesResource resource = get(client, apiVersion, kind, namespace, name);
        if (resource == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, kind + "/" + namespace + "/" + name + " not found");
        }

        var argoApps = new ArgoApplications(client);
        GenericKubernetesResource current = resource;
        for (int hop = 0; hop <= MAX_OWNER_HOPS; hop++) {
            ManagedBy managedBy = ManagedBy.fromMetadata(current.getMetadata());
            if (managedBy == null) {
                managedBy = argoByInstanceLabel(current.getMetadata(), namespace, argoApps);
            }
            if (managedBy != null) {
                String via = current == resource ? null : current.getKind() + "/" + current.getMetadata().getName();
                return enrich(client, argoApps, managedBy, current, via);
            }
            OwnerReference controller = controllerOf(current.getMetadata());
            if (controller == null) {
                break;
            }
            GenericKubernetesResource owner;
            try {
                owner = get(client, controller.getApiVersion(), controller.getKind(), namespace, controller.getName());
            } catch (KubernetesClientException e) {
                // An owner this kubeconfig can't read, or a kind that can't be
                // resolved: stop here rather than fail the whole answer.
                log.debug("Can't follow owner {}/{}: {}", controller.getKind(), controller.getName(), e.getMessage());
                owner = null;
            }
            if (owner == null) {
                break;
            }
            current = owner;
        }
        return ManagementDto.unmanaged();
    }

    /**
     * Whether something other than Helm itself manages a Helm release — the
     * case where `helm upgrade` from KubeMind fights a GitOps tool. Argo CD
     * deploys charts without Helm's own release records, but one installed with
     * Helm first and adopted later keeps them, so the release still shows up on
     * the Helm page.
     */
    public ManagementDto describeHelmRelease(long clusterId, String namespace, String releaseName) {
        KubernetesClient client = clientFactory.getClient(clusterId);
        var argoApps = new ArgoApplications(client);
        for (GenericKubernetesResource app : argoApps.all()) {
            if (!namespace.equals(str(app, "spec", "destination", "namespace"))) {
                continue;
            }
            for (Map<String, Object> source : sources(app)) {
                if (source.get("chart") == null && source.get("helm") == null) {
                    continue;
                }
                Object configured = source.get("helm") instanceof Map<?, ?> helm ? helm.get("releaseName") : null;
                String effective = configured instanceof String s && !s.isBlank() ? s : app.getMetadata().getName();
                if (releaseName.equals(effective)) {
                    var managedBy = new ManagedBy(ManagedBy.ARGOCD, "Application",
                        app.getMetadata().getNamespace(), app.getMetadata().getName());
                    return argo(client, managedBy, app, null, null);
                }
            }
        }
        for (String apiVersion : FLUX_HELMRELEASE_APIS) {
            List<GenericKubernetesResource> releases = listAnyNamespace(client, apiVersion, "HelmRelease");
            if (releases == null) {
                continue;
            }
            for (GenericKubernetesResource hr : releases) {
                String target = Objects.requireNonNullElse(str(hr, "spec", "targetNamespace"), hr.getMetadata().getNamespace());
                String configured = str(hr, "spec", "releaseName");
                String effective = configured != null ? configured
                    : str(hr, "spec", "targetNamespace") != null
                        ? str(hr, "spec", "targetNamespace") + "-" + hr.getMetadata().getName()
                        : hr.getMetadata().getName();
                if (namespace.equals(target) && releaseName.equals(effective)) {
                    return fluxHelmRelease(new ManagedBy(ManagedBy.FLUX, "HelmRelease",
                        hr.getMetadata().getNamespace(), hr.getMetadata().getName()), hr, null);
                }
            }
            break;
        }
        return ManagementDto.unmanaged();
    }

    // ── Argo CD ──────────────────────────────────────────────────────────────

    /**
     * Argo CD's default label tracking: `app.kubernetes.io/instance=<app>`.
     * Helm charts set that same label to their release name, so it only counts
     * when an Application of that name actually deploys into this namespace.
     */
    private ManagedBy argoByInstanceLabel(ObjectMeta meta, String namespace, ArgoApplications apps) {
        String instance = meta.getLabels() == null ? null : meta.getLabels().get("app.kubernetes.io/instance");
        if (instance == null || instance.isBlank()) {
            return null;
        }
        for (GenericKubernetesResource app : apps.all()) {
            String destination = str(app, "spec", "destination", "namespace");
            if (instance.equals(app.getMetadata().getName()) && (destination == null || destination.equals(namespace))) {
                return new ManagedBy(ManagedBy.ARGOCD, "Application", app.getMetadata().getNamespace(), instance);
            }
        }
        return null;
    }

    private ManagementDto enrich(KubernetesClient client, ArgoApplications apps, ManagedBy managedBy,
                                 GenericKubernetesResource managed, String via) {
        return switch (managedBy.tool()) {
            case ManagedBy.ARGOCD -> {
                GenericKubernetesResource app = apps.find(managedBy.namespace(), managedBy.name());
                yield app == null ? unknownPolicy(managedBy, via) : argo(client, managedBy, app, managed, via);
            }
            case ManagedBy.FLUX -> "Kustomization".equals(managedBy.kind())
                ? fluxKustomization(client, managedBy, via)
                : fluxHelmRelease(managedBy, findFlux(client, FLUX_HELMRELEASE_APIS, "HelmRelease", managedBy), via);
            default -> helm(managedBy, managed, via);
        };
    }

    private ManagementDto argo(KubernetesClient client, ManagedBy managedBy, GenericKubernetesResource app,
                               GenericKubernetesResource managed, String via) {
        String appNamespace = app.getMetadata().getNamespace();
        Map<String, Object> automated = map(app, "spec", "syncPolicy", "automated");
        boolean autoSync = automated != null;
        boolean selfHeal = autoSync && Boolean.TRUE.equals(automated.get("selfHeal"));
        boolean prune = autoSync && Boolean.TRUE.equals(automated.get("prune"));

        List<String> ignored = managed == null ? List.of() : ignoredFields(app, managed);
        String resourceStatus = managed == null ? null : resourceStatus(app, managed);

        // Without auto-sync a manual change survives until someone syncs; with
        // auto-sync but no self-heal Argo CD only syncs on a new Git revision.
        ManualChanges manual = selfHeal ? ManualChanges.REVERTED_AUTOMATICALLY : ManualChanges.OVERWRITTEN_ON_NEXT_SYNC;

        return new ManagementDto(ManagedBy.ARGOCD, "Application", appNamespace, app.getMetadata().getName(), via,
            argoSource(app), new Policy(autoSync, selfHeal, prune, false, null),
            str(app, "status", "sync", "status"), resourceStatus, ignored, manual,
            argoConsoleUrl(client, appNamespace, app.getMetadata().getName()));
    }

    /** The source that holds the manifests — in a multi-source app, the one that isn't just a `ref` for values files. */
    private static Source argoSource(GenericKubernetesResource app) {
        List<Map<String, Object>> sources = sources(app);
        Map<String, Object> chosen = sources.stream().filter(s -> s.get("ref") == null).findFirst()
            .orElse(sources.isEmpty() ? null : sources.get(0));
        if (chosen == null) {
            return null;
        }
        return new Source(asString(chosen.get("repoURL")), asString(chosen.get("path")),
            asString(chosen.get("chart")), asString(chosen.get("targetRevision")));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> sources(GenericKubernetesResource app) {
        Map<String, Object> single = map(app, "spec", "source");
        if (single != null) {
            return List.of(single);
        }
        Object many = path(app.getAdditionalProperties(), "spec", "sources");
        if (many instanceof List<?> list) {
            List<Map<String, Object>> out = new ArrayList<>();
            list.forEach(s -> {
                if (s instanceof Map<?, ?> m) out.add((Map<String, Object>) m);
            });
            return out;
        }
        return List.of();
    }

    /** spec.ignoreDifferences entries that apply to this object — Argo CD won't revert changes there. */
    private static List<String> ignoredFields(GenericKubernetesResource app, GenericKubernetesResource managed) {
        Object entries = path(app.getAdditionalProperties(), "spec", "ignoreDifferences");
        if (!(entries instanceof List<?> list)) {
            return List.of();
        }
        String group = groupOf(managed.getApiVersion());
        List<String> fields = new ArrayList<>();
        for (Object entry : list) {
            if (!(entry instanceof Map<?, ?> e)) continue;
            if (!managed.getKind().equals(e.get("kind"))) continue;
            if (!group.equals(Objects.requireNonNullElse(e.get("group"), ""))) continue;
            if (e.get("name") != null && !e.get("name").equals(managed.getMetadata().getName())) continue;
            if (e.get("namespace") != null && !e.get("namespace").equals(managed.getMetadata().getNamespace())) continue;
            for (String key : List.of("jsonPointers", "jqPathExpressions")) {
                if (e.get(key) instanceof List<?> values) {
                    values.forEach(v -> fields.add(String.valueOf(v)));
                }
            }
        }
        return fields;
    }

    /** status.resources[] is Argo CD's per-object verdict: Synced or OutOfSync. */
    private static String resourceStatus(GenericKubernetesResource app, GenericKubernetesResource managed) {
        Object entries = path(app.getAdditionalProperties(), "status", "resources");
        if (!(entries instanceof List<?> list)) {
            return null;
        }
        String group = groupOf(managed.getApiVersion());
        for (Object entry : list) {
            if (entry instanceof Map<?, ?> e
                    && managed.getKind().equals(e.get("kind"))
                    && group.equals(Objects.requireNonNullElse(e.get("group"), ""))
                    && managed.getMetadata().getName().equals(e.get("name"))
                    && Objects.equals(managed.getMetadata().getNamespace(), e.get("namespace"))) {
                return asString(e.get("status"));
            }
        }
        return null;
    }

    /** argocd-cm's `url` is the one place Argo CD records its own address. */
    private static String argoConsoleUrl(KubernetesClient client, String appNamespace, String appName) {
        try {
            ConfigMap cm = client.configMaps().inNamespace(appNamespace).withName("argocd-cm").get();
            String url = cm == null || cm.getData() == null ? null : cm.getData().get("url");
            if (url == null || url.isBlank() || !(url.startsWith("https://") || url.startsWith("http://"))) {
                return null;
            }
            return url.replaceAll("/+$", "") + "/applications/" + appNamespace + "/" + appName;
        } catch (KubernetesClientException e) {
            return null;
        }
    }

    // ── Flux ─────────────────────────────────────────────────────────────────

    private ManagementDto fluxKustomization(KubernetesClient client, ManagedBy managedBy, String via) {
        GenericKubernetesResource ks = findFlux(client, FLUX_KUSTOMIZATION_APIS, "Kustomization", managedBy);
        if (ks == null) {
            return unknownPolicy(managedBy, via);
        }
        boolean suspended = Boolean.TRUE.equals(path(ks.getAdditionalProperties(), "spec", "suspend"));
        String repoUrl = null;
        Map<String, Object> sourceRef = map(ks, "spec", "sourceRef");
        if (sourceRef != null && sourceRef.get("kind") != null && sourceRef.get("name") != null) {
            String sourceNs = Objects.requireNonNullElse(asString(sourceRef.get("namespace")), ks.getMetadata().getNamespace());
            GenericKubernetesResource source = findFlux(client, FLUX_SOURCE_APIS, asString(sourceRef.get("kind")),
                new ManagedBy(ManagedBy.FLUX, asString(sourceRef.get("kind")), sourceNs, asString(sourceRef.get("name"))));
            repoUrl = source == null ? null : str(source, "spec", "url");
        }
        return new ManagementDto(ManagedBy.FLUX, "Kustomization", ks.getMetadata().getNamespace(),
            ks.getMetadata().getName(), via,
            new Source(repoUrl, str(ks, "spec", "path"), null, str(ks, "status", "lastAppliedRevision")),
            new Policy(true, !suspended, Boolean.TRUE.equals(path(ks.getAdditionalProperties(), "spec", "prune")),
                suspended, str(ks, "spec", "interval")),
            readiness(ks), null, List.of(),
            // kustomize-controller re-applies the whole set every interval, so drift doesn't survive it.
            suspended ? ManualChanges.KEPT_WHILE_SUSPENDED : ManualChanges.REVERTED_AUTOMATICALLY,
            null);
    }

    private ManagementDto fluxHelmRelease(ManagedBy managedBy, GenericKubernetesResource hr, String via) {
        if (hr == null) {
            return unknownPolicy(managedBy, via);
        }
        boolean suspended = Boolean.TRUE.equals(path(hr.getAdditionalProperties(), "spec", "suspend"));
        // helm-controller only corrects in-cluster drift when drift detection is on;
        // otherwise it acts on a changed chart or values, like `helm upgrade`.
        boolean correctsDrift = "enabled".equals(str(hr, "spec", "driftDetection", "mode"));
        ManualChanges manual = suspended ? ManualChanges.KEPT_WHILE_SUSPENDED
            : correctsDrift ? ManualChanges.REVERTED_AUTOMATICALLY : ManualChanges.OVERWRITTEN_ON_NEXT_SYNC;
        return new ManagementDto(ManagedBy.FLUX, "HelmRelease", hr.getMetadata().getNamespace(),
            hr.getMetadata().getName(), via,
            new Source(null, null, str(hr, "spec", "chart", "spec", "chart"),
                // Either may be missing (no reconcile yet, no version pin), unlike requireNonNullElse's default.
                str(hr, "status", "lastAttemptedRevision") != null
                    ? str(hr, "status", "lastAttemptedRevision") : str(hr, "spec", "chart", "spec", "version")),
            new Policy(true, correctsDrift && !suspended, false, suspended, str(hr, "spec", "interval")),
            readiness(hr), null, List.of(), manual, null);
    }

    private static GenericKubernetesResource findFlux(KubernetesClient client, List<String> apiVersions, String kind,
                                                      ManagedBy managedBy) {
        if (managedBy.namespace() == null) {
            return null;
        }
        for (String apiVersion : apiVersions) {
            try {
                return client.genericKubernetesResources(namespacedCrd(apiVersion, kind))
                    .inNamespace(managedBy.namespace()).withName(managedBy.name()).get();
            } catch (KubernetesClientException e) {
                // This version isn't served (or not readable) — try the next one.
                log.debug("Flux {} {} not readable: {}", apiVersion, kind, e.getMessage());
            }
        }
        return null;
    }

    private static String readiness(GenericKubernetesResource fluxObject) {
        Object conditions = path(fluxObject.getAdditionalProperties(), "status", "conditions");
        if (conditions instanceof List<?> list) {
            for (Object c : list) {
                if (c instanceof Map<?, ?> m && "Ready".equals(m.get("type"))) {
                    return "True".equals(m.get("status")) ? "Ready" : "NotReady";
                }
            }
        }
        return null;
    }

    // ── Plain Helm ───────────────────────────────────────────────────────────

    private static ManagementDto helm(ManagedBy managedBy, GenericKubernetesResource managed, String via) {
        Map<String, String> labels = managed.getMetadata().getLabels();
        String chart = labels == null ? null : labels.get("helm.sh/chart");
        return new ManagementDto(ManagedBy.HELM, "Release",
            Objects.requireNonNullElse(managedBy.namespace(), managed.getMetadata().getNamespace()),
            managedBy.name(), via, new Source(null, null, chart, null), null, null, null, List.of(),
            ManualChanges.OVERWRITTEN_ON_NEXT_UPGRADE, null);
    }

    private static ManagementDto unknownPolicy(ManagedBy managedBy, String via) {
        return new ManagementDto(managedBy.tool(), managedBy.kind(), managedBy.namespace(), managedBy.name(), via,
            null, null, null, null, List.of(), ManualChanges.UNKNOWN, null);
    }

    // ── Reading ──────────────────────────────────────────────────────────────

    /** Lists Argo CD Applications once per request, and only if something needs them. */
    private static final class ArgoApplications {
        private final KubernetesClient client;
        private List<GenericKubernetesResource> all;

        ArgoApplications(KubernetesClient client) {
            this.client = client;
        }

        List<GenericKubernetesResource> all() {
            if (all == null) {
                List<GenericKubernetesResource> listed = listAnyNamespace(client, ARGO_APP_API, "Application");
                all = listed == null ? List.of() : listed;
            }
            return all;
        }

        GenericKubernetesResource find(String namespace, String name) {
            return all().stream()
                .filter(a -> name.equals(a.getMetadata().getName()))
                .filter(a -> namespace == null || namespace.equals(a.getMetadata().getNamespace()))
                .findFirst().orElse(null);
        }
    }

    /** Null when the kind isn't served here or this kubeconfig can't list it. */
    private static List<GenericKubernetesResource> listAnyNamespace(KubernetesClient client, String apiVersion, String kind) {
        try {
            return client.genericKubernetesResources(namespacedCrd(apiVersion, kind)).inAnyNamespace().list().getItems();
        } catch (KubernetesClientException e) {
            log.debug("Can't list {} {}: {}", apiVersion, kind, e.getMessage());
            return null;
        }
    }

    /**
     * Argo CD's and Flux's kinds, addressed directly. The (apiVersion, kind)
     * form resolves CRDs through API discovery first, which fails with a
     * non-404 error on a cluster where the CRD isn't installed — here the
     * plural and scope are known, so a missing CRD is just a clean 404.
     */
    private static ResourceDefinitionContext namespacedCrd(String apiVersion, String kind) {
        String lower = kind.toLowerCase(java.util.Locale.ROOT);
        String plural = lower.endsWith("y") ? lower.substring(0, lower.length() - 1) + "ies" : lower + "s";
        return new ResourceDefinitionContext.Builder()
            .withGroup(groupOf(apiVersion))
            .withVersion(apiVersion.substring(apiVersion.indexOf('/') + 1))
            .withKind(kind)
            .withPlural(plural)
            .withNamespaced(true)
            .build();
    }

    private static GenericKubernetesResource get(KubernetesClient client, String apiVersion, String kind,
                                                 String namespace, String name) {
        try {
            return client.genericKubernetesResources(apiVersion, kind).inNamespace(namespace).withName(name).get();
        } catch (KubernetesClientException e) {
            if (e.getCode() == 404) {
                return null;
            }
            throw e;
        }
    }

    private static OwnerReference controllerOf(ObjectMeta meta) {
        if (meta.getOwnerReferences() == null) {
            return null;
        }
        return meta.getOwnerReferences().stream()
            .filter(r -> Boolean.TRUE.equals(r.getController()))
            .findFirst().orElse(null);
    }

    private static String groupOf(String apiVersion) {
        int slash = apiVersion == null ? -1 : apiVersion.indexOf('/');
        return slash < 0 ? "" : apiVersion.substring(0, slash);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(GenericKubernetesResource r, String... keys) {
        return path(r.getAdditionalProperties(), keys) instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
    }

    private static String str(GenericKubernetesResource r, String... keys) {
        return asString(path(r.getAdditionalProperties(), keys));
    }

    private static Object path(Map<String, Object> root, String... keys) {
        Object current = root;
        for (String key : keys) {
            if (!(current instanceof Map<?, ?> m)) {
                return null;
            }
            current = m.get(key);
        }
        return current;
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
