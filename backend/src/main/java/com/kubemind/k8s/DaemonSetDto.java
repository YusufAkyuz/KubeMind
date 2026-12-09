package com.kubemind.k8s;

public record DaemonSetDto(
    String name,
    String namespace,
    int desired,
    int ready,
    int available,
    String image,
    String creationTimestamp,
    /** Which tool owns this object, from its own markers — see ManagedBy; null when none. */
    ManagedBy managedBy
) {}
