package com.kubemind.gitops;

import java.util.List;

/**
 * Who manages a resource and what happens to a change made to it by hand.
 *
 * @param tool           ArgoCD, Flux or Helm; null when nothing manages it
 * @param ownerKind      Application, Kustomization, HelmRelease, or Release (plain Helm)
 * @param ownerNamespace where the owner lives; null when unknown
 * @param ownerName      the owner's name
 * @param via            the object the marker was found on when it isn't the resource
 *                       itself, e.g. "Deployment/api" for one of its pods; null otherwise
 * @param source         where the desired state comes from; null when unknown
 * @param policy         the owner's reconcile policy; null when it couldn't be read
 * @param syncStatus     the owner's overall state: Synced/OutOfSync (Argo CD), Ready/NotReady (Flux)
 * @param resourceStatus Argo CD's verdict on this one object, when it reports one
 * @param ignoredFields  fields the owner is told to ignore on this object
 *                       (Argo CD ignoreDifferences) — changes there aren't reverted
 * @param manualChanges  what happens to a change made outside the owner — see {@link ManualChanges}
 * @param consoleUrl     a link to the owner in its own UI, when known
 */
public record ManagementDto(
    String tool,
    String ownerKind,
    String ownerNamespace,
    String ownerName,
    String via,
    Source source,
    Policy policy,
    String syncStatus,
    String resourceStatus,
    List<String> ignoredFields,
    ManualChanges manualChanges,
    String consoleUrl
) {
    public record Source(String repoUrl, String path, String chart, String revision) {}

    public record Policy(boolean autoSync, boolean selfHeal, boolean prune, boolean suspended, String interval) {}

    public enum ManualChanges {
        /** Undone by the owner on its own, typically within minutes (Argo CD self-heal, Flux). */
        REVERTED_AUTOMATICALLY,
        /** Left in place, but overwritten by the owner's next sync; the owner shows drift until then. */
        OVERWRITTEN_ON_NEXT_SYNC,
        /** Left in place until the next `helm upgrade` of the release. */
        OVERWRITTEN_ON_NEXT_UPGRADE,
        /** The owner is suspended, so the change stays until it's resumed. */
        KEPT_WHILE_SUSPENDED,
        /** Managed, but the owner's policy couldn't be read (permissions, missing CRD). */
        UNKNOWN,
        /** Nothing manages this object: a change made here is the change. */
        KEPT
    }

    static ManagementDto unmanaged() {
        return new ManagementDto(null, null, null, null, null, null, null, null, null, List.of(),
            ManualChanges.KEPT, null);
    }
}
