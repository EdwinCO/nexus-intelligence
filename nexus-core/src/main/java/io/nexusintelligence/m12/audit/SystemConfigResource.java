package io.nexusintelligence.m12.audit;

import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.*;

@Path("/api/v1/config")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class SystemConfigResource {

    @Inject
    DataSource dataSource;

    @Inject
    AuditService auditService;

    @GET
    public Response listAll(@QueryParam("category") String category) {
        String sql = category != null && !category.isBlank()
                ? "SELECT config_key, config_value, category, description, updated_by, updated_at FROM nx_system_config WHERE category = ? ORDER BY category, config_key"
                : "SELECT config_key, config_value, category, description, updated_by, updated_at FROM nx_system_config ORDER BY category, config_key";
        List<Map<String, Object>> items = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            if (category != null && !category.isBlank()) {
                ps.setString(1, category);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("key", rs.getString("config_key"));
                    m.put("value", rs.getString("config_value"));
                    m.put("category", rs.getString("category"));
                    m.put("description", rs.getString("description"));
                    m.put("updatedBy", rs.getString("updated_by"));
                    m.put("updatedAt", rs.getTimestamp("updated_at") != null ? rs.getTimestamp("updated_at").toInstant().toString() : null);
                    items.add(m);
                }
            }
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
        return Response.ok(Map.of("items", items)).build();
    }

    @PUT
    @Path("/{key}")
    public Response upsert(@PathParam("key") String key, Map<String, String> body,
                           @HeaderParam("X-Nexus-Actor") @DefaultValue("admin@nexus.local") String actor) {
        if (key == null || key.isBlank() || key.length() > 80) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("error", "La clave del parametro debe tener entre 1 y 80 caracteres")).build();
        }
        String newValue = body.getOrDefault("value", "");
        String category = body.getOrDefault("category", "GENERAL");
        String description = body.getOrDefault("description", "");
        String reason = body.getOrDefault("reason", "Actualizacion de configuracion desde consola");

        String oldValue = getValue(key, null);
        String sql = """
                INSERT INTO nx_system_config (config_key, config_value, category, description, updated_by, updated_at)
                VALUES (?, ?, ?, ?, ?, NOW())
                ON CONFLICT (config_key) DO UPDATE
                SET config_value = EXCLUDED.config_value,
                    updated_by = EXCLUDED.updated_by,
                    updated_at = NOW()
                """;
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, key);
            ps.setString(2, newValue);
            ps.setString(3, category);
            ps.setString(4, description);
            ps.setString(5, actor);
            ps.executeUpdate();
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }

        auditService.record("org-default", actor, "CONFIG_UPDATE", "SYSTEM_CONFIG", key,
                reason,
                oldValue != null ? "{\"value\":\"" + oldValue.replace("\"", "'") + "\"}" : null,
                "{\"value\":\"" + newValue.replace("\"", "'") + "\"}",
                null);

        return Response.ok(Map.of("key", key, "value", newValue, "updated", true)).build();
    }

    public String getValue(String key, String fallback) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT config_value FROM nx_system_config WHERE config_key = ?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) return rs.getString(1);
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }
}
