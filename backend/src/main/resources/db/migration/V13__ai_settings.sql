-- Which model answers, when an admin picks it in the UI rather than through
-- KUBEMIND_AI_PROVIDER (which wins when set). At most one row: the choice is
-- the installation's, not a user's. No row means the local Ollama defaults.
CREATE TABLE ai_settings (
    id                   SMALLINT      PRIMARY KEY CHECK (id = 1),
    provider             VARCHAR(16)   NOT NULL,
    -- Blank means the provider's default (Ollama: OLLAMA_MODEL / OLLAMA_BASE_URL).
    model                VARCHAR(128)  NOT NULL,
    base_url             VARCHAR(512)  NOT NULL,
    -- AES-256-GCM via CryptoService, like clusters.kubeconfig_encrypted.
    api_key_encrypted    TEXT,
    -- NULL: on while the model is on the private network, off once it isn't.
    background_summaries BOOLEAN,
    updated_by           VARCHAR(255)  NOT NULL,
    updated_at           TIMESTAMPTZ   NOT NULL
);
