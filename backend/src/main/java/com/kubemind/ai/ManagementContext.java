package com.kubemind.ai;

import com.kubemind.gitops.GitOpsService;
import com.kubemind.gitops.ManagementDto;
import com.kubemind.gitops.ManagementDto.ManualChanges;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Tells the model who manages the resource it's explaining. Without it, the
 * natural advice — "kubectl edit / scale this" — is wrong for anything under
 * Argo CD or Flux: the change is undone, or silently becomes drift. With it the
 * model can point at where the lasting fix belongs.
 */
final class ManagementContext {

    private static final Logger log = LoggerFactory.getLogger(ManagementContext.class);

    private ManagementContext() {}

    /** Appends a MANAGED BY section, or nothing when unmanaged or unreadable — never fails the Explain. */
    static void append(StringBuilder sb, GitOpsService gitOps, long clusterId, String kind, String namespace, String name) {
        ManagementDto m;
        try {
            m = gitOps.describe(clusterId, kind, namespace, name);
        } catch (RuntimeException e) {
            log.debug("Management lookup for the AI context failed for {}/{}/{}: {}", kind, namespace, name, e.getMessage());
            return;
        }
        if (m.tool() == null) {
            return;
        }
        sb.append("\n=== MANAGED BY ===\n");
        sb.append(toolName(m.tool())).append(' ').append(m.ownerKind()).append(' ')
            .append(m.ownerNamespace() != null ? m.ownerNamespace() + "/" : "").append(m.ownerName());
        if (m.via() != null) {
            sb.append(" (through ").append(m.via()).append(", which owns this object)");
        }
        sb.append('\n');
        if (m.source() != null) {
            var s = m.source();
            sb.append("desired state from:");
            // A repo URL can carry credentials (https://user:token@host/...).
            if (s.repoUrl() != null) sb.append(" repo ").append(Redactor.redactText(s.repoUrl()));
            if (s.path() != null) sb.append(" path ").append(s.path());
            if (s.chart() != null) sb.append(" chart ").append(s.chart());
            if (s.revision() != null) sb.append(" @ ").append(s.revision());
            sb.append('\n');
        }
        if (m.syncStatus() != null) {
            sb.append("owner status: ").append(m.syncStatus());
            if (m.resourceStatus() != null) sb.append("; this object: ").append(m.resourceStatus());
            sb.append('\n');
        }
        if (!m.ignoredFields().isEmpty()) {
            sb.append("fields the owner ignores on this object: ").append(String.join(", ", m.ignoredFields())).append('\n');
        }
        sb.append("manual changes: ").append(describe(m.manualChanges(), toolName(m.tool()))).append('\n');
    }

    private static String describe(ManualChanges manual, String tool) {
        return switch (manual) {
            case REVERTED_AUTOMATICALLY -> "reverted automatically by " + tool
                + " within minutes. A lasting fix must be made in the desired-state source above, not with kubectl.";
            case OVERWRITTEN_ON_NEXT_SYNC -> "kept until the next " + tool
                + " sync, which overwrites them; until then the object shows as drift. A lasting fix belongs in the desired-state source.";
            case OVERWRITTEN_ON_NEXT_UPGRADE -> "kept until the next helm upgrade of this release, which overwrites them. "
                + "A lasting fix belongs in the release's values.";
            case KEPT_WHILE_SUSPENDED -> tool + " reconciliation is suspended, so changes stay until it is resumed.";
            case UNKNOWN -> "managed by " + tool + ", but its sync policy couldn't be read; assume changes may be reverted.";
            case KEPT -> "not managed by any tool.";
        };
    }

    private static String toolName(String tool) {
        return "ArgoCD".equals(tool) ? "Argo CD" : tool;
    }
}
