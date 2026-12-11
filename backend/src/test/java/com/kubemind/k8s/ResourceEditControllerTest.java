package com.kubemind.k8s;

import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;

import static org.assertj.core.api.Assertions.assertThat;

class ResourceEditControllerTest {

    /**
     * The masked view is open to everyone who can reach the cluster; this is the
     * one line that keeps the unmasked one from being the same. Nothing else in
     * the test suite would notice it going missing.
     */
    @Test
    void revealingASecretsYamlIsAdminOnly() throws Exception {
        var reveal = ResourceEditController.class.getMethod("revealYaml",
            long.class, String.class, String.class, String.class, Authentication.class);

        assertThat(reveal.getAnnotation(PreAuthorize.class))
            .isNotNull()
            .extracting(PreAuthorize::value)
            .isEqualTo("hasRole('ADMIN')");
    }
}
