package com.kubemind.k8s;

import io.fabric8.kubernetes.api.model.GenericKubernetesResource;
import io.fabric8.kubernetes.client.utils.Serialization;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.Set;

/**
 * Shared manifest parsing/validation for the generic resource endpoints
 * (create, edit). Kept in one place so the same rules — kind allowlist,
 * required name, namespace must match — apply everywhere a user submits
 * raw YAML.
 */
public final class ManifestValidation {

    /** Well-known apiVersion per kind, used to build minimal "lookup" manifests. */
    static final Map<String, String> KIND_API_VERSIONS = Map.ofEntries(
        Map.entry("Pod", "v1"),
        Map.entry("Namespace", "v1"),
        Map.entry("Service", "v1"),
        Map.entry("ConfigMap", "v1"),
        Map.entry("Secret", "v1"),
        Map.entry("PersistentVolumeClaim", "v1"),
        Map.entry("Deployment", "apps/v1"),
        Map.entry("StatefulSet", "apps/v1"),
        Map.entry("DaemonSet", "apps/v1"),
        Map.entry("Job", "batch/v1"),
        Map.entry("CronJob", "batch/v1"),
        Map.entry("Ingress", "networking.k8s.io/v1"),
        Map.entry("HorizontalPodAutoscaler", "autoscaling/v2"),
        Map.entry("ServiceAccount", "v1"),
        Map.entry("Role", "rbac.authorization.k8s.io/v1"),
        Map.entry("RoleBinding", "rbac.authorization.k8s.io/v1"),
        Map.entry("ClusterRole", "rbac.authorization.k8s.io/v1"),
        Map.entry("ClusterRoleBinding", "rbac.authorization.k8s.io/v1")
    );

    /**
     * Kinds whose creation is itself a privilege-escalation path: anyone who can
     * write a RoleBinding or ClusterRoleBinding can bind themselves (or a
     * ServiceAccount they control) to cluster-admin. A deployment running without
     * cluster-admin must therefore not offer these at all — see
     * {@link com.kubemind.config.PrivilegedFeatures}.
     */
    static final Set<String> RBAC_KINDS =
        Set.of("ServiceAccount", "Role", "RoleBinding", "ClusterRole", "ClusterRoleBinding");

    /** The allowlist minus the escalation-capable kinds when privileged features are off. */
    static Set<String> withoutRbacKinds(Set<String> kinds) {
        return kinds.stream().filter(k -> !RBAC_KINDS.contains(k))
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    /**
     * How Edit-with-AI marks a credential it hid from the model:
     * {@code __KUBEMIND_REDACTED_<n>__} (see ai/ManifestCredentialMask). Declared
     * here, not there, because this package is the one that must refuse to write
     * it — and k8s doesn't depend on ai.
     */
    public static final String MASK_PLACEHOLDER_PREFIX = "__KUBEMIND_REDACTED_";

    /**
     * What the YAML view shows where a Secret's values are (see
     * {@link ResourceEditService#getYaml}). It is a stand-in for display, never
     * a value: a Secret that still contains it must not be written.
     */
    static final String SECRET_VALUE_MASK = "[REDACTED]";

    private ManifestValidation() {}

    record Identity(String kind, String name) {}

    /** Full validation: enforces the kind allowlist, a required name, and a matching namespace. */
    static Identity parseAndValidate(String yaml, String ns, Set<String> allowedKinds) {
        var parsed = parseAndValidateShape(yaml, allowedKinds);

        String parsedNs = parsed.getMetadata().getNamespace();
        if (parsedNs != null && !parsedNs.isBlank() && !parsedNs.equals(ns)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "metadata.namespace ('" + parsedNs + "') must match the target namespace '" + ns
                + "', or be omitted");
        }

        return new Identity(parsed.getKind(), parsed.getMetadata().getName());
    }

    /** Same as {@link #parseAndValidate} but for cluster-scoped kinds (e.g. Namespace) — no ns to match. */
    static Identity parseAndValidateClusterScoped(String yaml, Set<String> allowedKinds) {
        var parsed = parseAndValidateShape(yaml, allowedKinds);
        return new Identity(parsed.getKind(), parsed.getMetadata().getName());
    }

    private static GenericKubernetesResource parseAndValidateShape(String yaml, Set<String> allowedKinds) {
        if (yaml == null || yaml.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Manifest is empty");
        }
        // The server puts the real values back before an AI edit reaches the
        // editor, so one of these only survives when the model mangled or
        // invented it. Applying it would write the placeholder over the
        // credential it stands for (same rule as masked Helm values).
        if (yaml.contains(MASK_PLACEHOLDER_PREFIX)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "This manifest contains a " + MASK_PLACEHOLDER_PREFIX + "n__ placeholder left by Edit with AI, "
                + "where a credential was hidden from the model. Put the real value back before applying, "
                + "or the placeholder would overwrite it.");
        }

        GenericKubernetesResource parsed;
        try {
            parsed = Serialization.unmarshal(yaml, GenericKubernetesResource.class);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid YAML: " + rootMessage(e));
        }

        String kind = parsed.getKind();
        if (kind == null || !allowedKinds.contains(kind)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Kind '" + kind + "' is not supported here. Supported kinds: "
                + String.join(", ", allowedKinds.stream().sorted().toList()));
        }

        if (parsed.getMetadata() == null || parsed.getMetadata().getName() == null
            || parsed.getMetadata().getName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "metadata.name is required");
        }

        // Belt and braces behind the editor's "reveal before you save" flow, the
        // same way masked Helm values are refused: saving the view as shown
        // would replace every credential in the Secret with the mask.
        if ("Secret".equals(kind) && yaml.contains(SECRET_VALUE_MASK)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "This Secret still has " + SECRET_VALUE_MASK + " where its values are hidden. An admin can reveal "
                + "them in the editor; otherwise replace each one with the value it should have. Saving it as "
                + "shown would overwrite the real values with the mask.");
        }

        return parsed;
    }

    /** Loose extraction for audit labeling only — never throws, never enforces rules. */
    static Identity extractBestEffort(String yaml) {
        try {
            var parsed = Serialization.unmarshal(yaml, GenericKubernetesResource.class);
            String kind = parsed.getKind() != null ? parsed.getKind() : "unknown";
            String name = parsed.getMetadata() != null && parsed.getMetadata().getName() != null
                ? parsed.getMetadata().getName() : "unknown";
            return new Identity(kind, name);
        } catch (Exception e) {
            return new Identity("unknown", "unknown");
        }
    }

    /** Builds a minimal manifest (apiVersion+kind+metadata only) used to look up a live object generically. */
    static String buildLookupManifest(String kind, String ns, String name) {
        return "apiVersion: " + apiVersionFor(kind) + "\n"
            + "kind: " + kind + "\n"
            + "metadata:\n"
            + "  name: " + name + "\n"
            + "  namespace: " + ns + "\n";
    }

    /** Same as {@link #buildLookupManifest} but for cluster-scoped kinds (e.g. Namespace) — no namespace field. */
    static String buildClusterScopedLookupManifest(String kind, String name) {
        return "apiVersion: " + apiVersionFor(kind) + "\n"
            + "kind: " + kind + "\n"
            + "metadata:\n"
            + "  name: " + name + "\n";
    }

    /** The apiVersion this app reads a kind under, or null for a kind it doesn't know. */
    public static String knownApiVersion(String kind) {
        return KIND_API_VERSIONS.get(kind);
    }

    private static String apiVersionFor(String kind) {
        String apiVersion = KIND_API_VERSIONS.get(kind);
        if (apiVersion == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Kind '" + kind + "' is not supported here");
        }
        return apiVersion;
    }

    static String rootMessage(Throwable t) {
        while (t.getCause() != null) t = t.getCause();
        return t.getMessage();
    }
}
