package io.nexusintelligence.security;

import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.Map;

@Path("/api/v1/auth")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class AuthResource {

    @Inject
    AuthService authService;

    @POST
    @Path("/login")
    public Response login(Map<String, String> body) {
        String email = body.getOrDefault("email", "");
        String password = body.getOrDefault("password", "");
        Map<String, Object> session = authService.login(email, password);
        if (session == null) {
            return Response.status(Response.Status.UNAUTHORIZED)
                    .entity(Map.of("error", "Credenciales invalidas o usuario inactivo")).build();
        }
        return Response.ok(session).build();
    }

    @POST
    @Path("/change-password")
    public Response changePassword(Map<String, String> body,
                                   @HeaderParam("X-Nexus-Actor") String actor) {
        if (actor == null || actor.isBlank()) {
            return Response.status(Response.Status.UNAUTHORIZED)
                    .entity(Map.of("error", "Sesion no autenticada")).build();
        }
        String current = body != null ? body.getOrDefault("currentPassword", "") : "";
        String next = body != null ? body.getOrDefault("newPassword", "") : "";
        if (next.length() < 10) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("error", "La nueva contrasena debe tener al menos 10 caracteres")).build();
        }
        String newToken = authService.changePassword(actor, current, next);
        if (newToken == null) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("error", "La contrasena actual es incorrecta")).build();
        }
        return Response.ok(Map.of("changed", true, "token", newToken, "message", "Contrasena actualizada correctamente")).build();
    }

    @GET
    @Path("/users")
    public Response listUsers() {
        return Response.ok(Map.of("items", authService.listUsers())).build();
    }

    @POST
    @Path("/users")
    public Response createUser(Map<String, String> body,
                               @HeaderParam("X-Nexus-Actor") @DefaultValue("admin@nexus.local") String actor) {
        String rawPass = body.get("password");
        if (rawPass == null || rawPass.length() < 10) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("error", "Debe indicar una contrasena de al menos 10 caracteres")).build();
        }
        try {
            Map<String, Object> user = authService.createUser(
                    body.getOrDefault("orgId", "org-default"),
                    body.get("email"),
                    body.get("fullName"),
                    body.getOrDefault("role", "ARCHITECT"),
                    rawPass,
                    actor
            );
            return Response.status(Response.Status.CREATED).entity(user).build();
        } catch (Exception e) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("error", e.getMessage())).build();
        }
    }
}
