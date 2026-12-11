package com.kubemind.k8s;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Generic view/edit YAML for any {@link ResourceEditService#EDITABLE_KINDS} kind.
 * Viewing is open to any authenticated user — which is why a Secret's values
 * come back masked, with a separate ADMIN-only, audited reveal. Applying an
 * edit requires ADMIN or ownership of the cluster (see ClusterAccessService).
 * Audited.
 */
@RestController
@RequestMapping("/api/clusters/{clusterId}/namespaces/{ns}/resources/{kind}/{name}/yaml")
public class ResourceEditController {

    private final ResourceEditService resourceEditService;

    public ResourceEditController(ResourceEditService resourceEditService) {
        this.resourceEditService = resourceEditService;
    }

    @GetMapping(produces = "application/yaml")
    public String getYaml(@PathVariable long clusterId, @PathVariable String ns,
                          @PathVariable String kind, @PathVariable String name) {
        return resourceEditService.getYaml(clusterId, kind, ns, name);
    }

    /** A Secret's YAML with its values in the clear: ADMIN-only, audited (REVEAL_SECRET). */
    @GetMapping(value = "/reveal", produces = "application/yaml")
    @PreAuthorize("hasRole('ADMIN')")
    public String revealYaml(@PathVariable long clusterId, @PathVariable String ns,
                             @PathVariable String kind, @PathVariable String name, Authentication auth) {
        return resourceEditService.revealYaml(auth.getName(), clusterId, kind, ns, name);
    }

    @PutMapping(consumes = {org.springframework.http.MediaType.TEXT_PLAIN_VALUE, "application/yaml"})
    @PreAuthorize("@clusterAccessService.canWrite(authentication, #clusterId)")
    public ResourceCreationService.CreatedResourceDto applyYaml(
        @PathVariable long clusterId, @PathVariable String ns,
        @PathVariable String kind, @PathVariable String name,
        @RequestBody String yaml, Authentication auth
    ) {
        return resourceEditService.applyYaml(auth.getName(), clusterId, kind, ns, name, yaml);
    }
}
