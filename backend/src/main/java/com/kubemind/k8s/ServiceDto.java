package com.kubemind.k8s;

import java.util.List;
import java.util.Map;

public record ServiceDto(
    String name,
    String namespace,
    String type,
    String clusterIP,
    List<String> ports,
    /** The TCP ports, the only ones a port-forward can carry; the UI offers Forward for each. */
    List<ForwardPort> forwardPorts,
    Map<String, String> selector,
    String creationTimestamp,
    /** Which tool owns this object, from its own markers — see ManagedBy; null when none. */
    ManagedBy managedBy
) {
    public record ForwardPort(int port, String name) {}
}
