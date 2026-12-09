package com.kubemind.k8s;

public record DeploymentDto(
    String name,
    String namespace,
    int desiredReplicas,
    int readyReplicas,
    int availableReplicas,
    String strategy,
    String image,
    String creationTimestamp,
    /** Which tool owns this object, from its own markers — see ManagedBy; null when none. */
    ManagedBy managedBy
) {}
