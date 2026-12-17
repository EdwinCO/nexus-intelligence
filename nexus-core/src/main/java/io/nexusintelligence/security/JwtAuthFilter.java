package io.nexusintelligence.security;

import jakarta.annotation.Priority;
import jakarta.inject.Inject;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.Provider;

import java.util.Map;

@Provider
@Priority(Priorities.AUTHENTICATION)
public class JwtAuthFilter implements ContainerRequestFilter {

    @Inject
    AuthService authService;

    @Override
    public void filter(ContainerRequestContext ctx) {
        if ("OPTIONS".equalsIgnoreCase(ctx.getMethod())) {
            return;
        }
        String path = ctx.getUriInfo().getPath();
        if (path == null) return;
        if (!path.startsWith("/")) path = "/" + path;

        // Public endpoints (health, OpenAPI, login, license status, webhook ingest, gateway uses own auth)
        if (!path.startsWith("/api/v1/")
                || path.equals("/api/v1/auth/login")
                || path.equals("/api/v1/license/status")
                || path.equals("/api/v1/license/fingerprint")
                || path.startsWith("/api/v1/apis/gateway/")
                || (path.startsWith("/api/v1/events/channels/") && path.endsWith("/ingest"))) {
            return;
        }

        String authHeader = ctx.getHeaderString("Authorization");
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            ctx.abortWith(Response.status(Response.Status.UNAUTHORIZED)
                    .entity(Map.of("error", "Se requiere token Bearer valido para acceder a la API administrativa"))
                    .build());
            return;
        }

        Map<String, String> claims = authService.verifyJwt(authHeader.substring(7).trim());
        if (claims == null) {
            ctx.abortWith(Response.status(Response.Status.UNAUTHORIZED)
                    .entity(Map.of("error", "Token de sesion invalido o expirado"))
                    .build());
            return;
        }

        String role = claims.getOrDefault("role", "");
        String email = claims.getOrDefault("email", "unknown");

        // Replace any client-supplied X-Nexus-Actor / X-Nexus-Role with verified JWT claims
        ctx.getHeaders().putSingle("X-Nexus-Actor", email);
        ctx.getHeaders().putSingle("X-Nexus-Role", role);
        ctx.setProperty("nexus.user.email", email);
        ctx.setProperty("nexus.user.role", role);

        // Enforce ADMIN role on sensitive administrative mutations
        boolean adminOnly = (path.equals("/api/v1/auth/users") && "POST".equalsIgnoreCase(ctx.getMethod()))
                || (path.startsWith("/api/v1/config/") && "PUT".equalsIgnoreCase(ctx.getMethod()))
                || (path.equals("/api/v1/license/activate") && "POST".equalsIgnoreCase(ctx.getMethod()));

        if (adminOnly && !"ADMIN".equalsIgnoreCase(role)) {
            ctx.abortWith(Response.status(Response.Status.FORBIDDEN)
                    .entity(Map.of("error", "Esta operacion requiere rol ADMIN"))
                    .build());
        }
    }
}
