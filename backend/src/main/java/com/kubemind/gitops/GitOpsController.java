package com.kubemind.gitops;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Read-only; cluster access is checked by ClusterAccessInterceptor like every /api/clusters/{id} route. */
@RestController
@RequestMapping("/api/clusters/{clusterId}/namespaces/{ns}")
public class GitOpsController {

    private final GitOpsService gitOpsService;

    public GitOpsController(GitOpsService gitOpsService) {
        this.gitOpsService = gitOpsService;
    }

    @GetMapping("/resources/{kind}/{name}/management")
    public ManagementDto resource(@PathVariable long clusterId, @PathVariable String ns,
                                  @PathVariable String kind, @PathVariable String name) {
        return gitOpsService.describe(clusterId, kind, ns, name);
    }

    @GetMapping("/helm/releases/{name}/management")
    public ManagementDto helmRelease(@PathVariable long clusterId, @PathVariable String ns, @PathVariable String name) {
        return gitOpsService.describeHelmRelease(clusterId, ns, name);
    }
}
