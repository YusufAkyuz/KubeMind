package com.kubemind.ai;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Where AI requests go, so the UI can say so before someone sends one.
 *
 * Not part of /api/config: that one answers before login, and which provider an
 * install uses (or the name of its internal model server) is not for anyone who
 * can merely reach the login page.
 */
@RestController
@RequestMapping("/api/ai/info")
public class AiInfoController {

    private final AiModels models;

    public AiInfoController(AiModels models) {
        this.models = models;
    }

    /** @param external see {@link AiProvider#external()} */
    public record AiInfoDto(String provider, String model, String host, boolean external) {}

    @GetMapping
    public AiInfoDto info() {
        AiProvider provider = models.describe();
        return new AiInfoDto(provider.label(), provider.model(), provider.host(), provider.external());
    }
}
