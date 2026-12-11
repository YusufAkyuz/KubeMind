package com.kubemind.common;

import java.util.Locale;

/**
 * SSRF guard for addresses people type in: cloud metadata endpoints hand out
 * the machine's own credentials. Private and localhost ranges stay allowed on
 * purpose — self-hosted users legitimately point at in-network servers.
 */
public final class CloudMetadata {

    private CloudMetadata() {}

    /** @param host as {@link java.net.URI#getHost()} returns it */
    public static boolean isMetadataHost(String host) {
        String h = host.toLowerCase(Locale.ROOT);
        return h.startsWith("169.254.") || h.equals("metadata.google.internal")
            || h.equals("metadata") || h.equals("[fd00:ec2::254]");
    }
}
