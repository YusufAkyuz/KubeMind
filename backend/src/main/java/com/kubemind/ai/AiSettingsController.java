package com.kubemind.ai;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * ADMIN only: one key and one model serve the whole installation.
 * Deliberately no {@code @Valid} on the body — a constraint violation would
 * carry the rejected value, and here that could be the API key.
 */
@RestController
@RequestMapping("/api/settings/ai")
@PreAuthorize("hasRole('ADMIN')")
public class AiSettingsController {

    private final AiSettingsService service;

    public AiSettingsController(AiSettingsService service) {
        this.service = service;
    }

    @GetMapping
    public AiSettingsService.View view() {
        return service.view();
    }

    @PutMapping
    public AiSettingsService.View save(@RequestBody AiSettingsService.Draft draft, Authentication auth) {
        return service.save(auth.getName(), draft);
    }

    @PostMapping("/test")
    public AiSettingsService.TestResult test(@RequestBody AiSettingsService.Draft draft) {
        return service.test(draft);
    }
}
