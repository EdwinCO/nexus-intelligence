package io.nexusintelligence.security;

import java.net.InetAddress;
import java.net.URI;

public final class EgressGuard {

    private EgressGuard() {}

    /**
     * Validates an outbound HTTP(S) URL against SSRF to cloud metadata, link-local,
     * multicast, or disallowed hosts.
     */
    public static URI validateOutboundUrl(String rawUrl, boolean allowLoopback, String allowedHostsCsv) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalArgumentException("URL de destino vacia");
        }
        URI uri = URI.create(rawUrl.trim());
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase() : "";
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new IllegalArgumentException("Solo se permiten esquemas http/https");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("Host de destino invalido");
        }

        // If an explicit allowlist is configured in UI, enforce it
        if (allowedHostsCsv != null && !allowedHostsCsv.isBlank()) {
            boolean matched = false;
            for (String allowed : allowedHostsCsv.split(",")) {
                String a = allowed.trim().toLowerCase();
                if (!a.isEmpty() && (host.equalsIgnoreCase(a) || host.toLowerCase().endsWith("." + a))) {
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                throw new IllegalArgumentException("Host '" + host + "' no autorizado por la politica security.egress.allowed_hosts");
            }
        }

        try {
            InetAddress[] addrs = InetAddress.getAllByName(host);
            for (InetAddress addr : addrs) {
                if (addr.isLinkLocalAddress() || addr.isAnyLocalAddress() || addr.isMulticastAddress()) {
                    throw new IllegalArgumentException("Destino bloqueado por proteccion SSRF (link-local/metadata): " + host);
                }
                if (!allowLoopback && addr.isLoopbackAddress()) {
                    throw new IllegalArgumentException("Destino loopback bloqueado por proteccion SSRF: " + host);
                }
                byte[] b = addr.getAddress();
                // Explicitly block AWS/GCP/Azure metadata IPv4 169.254.0.0/16
                if (b.length == 4 && (b[0] & 0xFF) == 169 && (b[1] & 0xFF) == 254) {
                    throw new IllegalArgumentException("Acceso a metadatos cloud (169.254.x.x) bloqueado");
                }
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("No se pudo resolver el host de destino: " + host);
        }
        return uri;
    }
}
