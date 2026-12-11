package com.kubemind.ai;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** The one row an admin's choice of model is kept in. {@link AiModels} decides whether it applies. */
@Entity
@Table(name = "ai_settings")
public class AiSettings {

    static final short ID = 1;

    @Id
    private Short id = ID;

    @Column(nullable = false)
    private String provider;

    @Column(nullable = false)
    private String model;

    @Column(name = "base_url", nullable = false)
    private String baseUrl;

    @Column(name = "api_key_encrypted", columnDefinition = "text")
    private String apiKeyEncrypted;

    @Column(name = "background_summaries")
    private Boolean backgroundSummaries;

    @Column(name = "updated_by", nullable = false)
    private String updatedBy;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected AiSettings() {} // JPA

    /**
     * @param model           blank for the provider's default
     * @param baseUrl         blank for the provider's default
     * @param apiKeyEncrypted null when the server needs none
     */
    AiSettings(AiProvider.Kind kind, String model, String baseUrl, String apiKeyEncrypted,
               Boolean backgroundSummaries, String updatedBy) {
        this.provider = kind.name();
        this.model = model;
        this.baseUrl = baseUrl;
        this.apiKeyEncrypted = apiKeyEncrypted;
        this.backgroundSummaries = backgroundSummaries;
        this.updatedBy = updatedBy;
        this.updatedAt = Instant.now();
    }

    AiProvider.Kind getKind() { return AiProvider.Kind.valueOf(provider); }
    String getModel() { return model; }
    String getBaseUrl() { return baseUrl; }
    String getApiKeyEncrypted() { return apiKeyEncrypted; }
    Boolean getBackgroundSummaries() { return backgroundSummaries; }
    String getUpdatedBy() { return updatedBy; }
    Instant getUpdatedAt() { return updatedAt; }
}
