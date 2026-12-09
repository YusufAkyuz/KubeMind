package com.kubemind.k8s;

import java.util.Map;

public record ConfigMapDto(
    String name,
    String namespace,
    Map<String, String> data,
    int binaryDataCount,
    String creationTimestamp,
    /** Which tool owns this object, from its own markers — see ManagedBy; null when none. */
    ManagedBy managedBy
) {}
