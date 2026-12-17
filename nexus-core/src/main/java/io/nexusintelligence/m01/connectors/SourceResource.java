package io.nexusintelligence.m01.connectors;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import io.nexusintelligence.m00.licensing.LicensingService;
import io.nexusintelligence.m12.audit.AuditService;
import io.nexusintelligence.m12.audit.SystemConfigResource;
import io.nexusintelligence.security.EgressGuard;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import javax.sql.DataSource;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.*;

@Path("/api/v1/sources")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class SourceResource {

    @Inject
    DataSource dataSource;

    @Inject
    ObjectMapper objectMapper;

    @Inject
    AuditService auditService;

    @Inject
    LicensingService licensingService;

    @Inject
    SystemConfigResource configResource;

    @GET
    public Response list(@QueryParam("orgId") @DefaultValue("org-default") String orgId) {
        List<Map<String, Object>> items = new ArrayList<>();
        String sql = "SELECT * FROM nx_source WHERE org_id = ? ORDER BY created_at DESC";
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, orgId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    items.add(mapRow(rs));
                }
            }
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
        return Response.ok(Map.of("items", items, "total", items.size())).build();
    }

    @POST
    public Response create(Map<String, Object> body,
                           @HeaderParam("X-Nexus-Actor") @DefaultValue("admin@nexus.local") String actor) {
        if (!licensingService.isModuleEnabled("M01")) {
            return Response.status(Response.Status.PAYMENT_REQUIRED)
                    .entity(Map.of("error", "Licencia inactiva o modulo M01 no habilitado")).build();
        }
        try {
            String id = "src-" + UUID.randomUUID().toString().substring(0, 8);
            String orgId = String.valueOf(body.getOrDefault("orgId", "org-default"));
            String env = String.valueOf(body.getOrDefault("environment", "DEV")).toUpperCase();
            String name = String.valueOf(body.getOrDefault("name", "")).trim();
            String type = String.valueOf(body.getOrDefault("connectorType", "POSTGRESQL")).toUpperCase();
            String owner = String.valueOf(body.getOrDefault("ownerName", actor));
            String purpose = String.valueOf(body.getOrDefault("purpose", "Interoperabilidad gobernada"));
            String configJson = objectMapper.writeValueAsString(body.getOrDefault("config", Map.of()));

            if (name.isBlank()) {
                return Response.status(Response.Status.BAD_REQUEST)
                        .entity(Map.of("error", "El nombre de la fuente es obligatorio")).build();
            }

            String sql = """
                    INSERT INTO nx_source (id, org_id, environment, name, connector_type, owner_name, purpose, config_json, health_status, created_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'REGISTERED', ?)
                    """;
            try (Connection c = dataSource.getConnection();
                 PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, id);
                ps.setString(2, orgId);
                ps.setString(3, env);
                ps.setString(4, name);
                ps.setString(5, type);
                ps.setString(6, owner);
                ps.setString(7, purpose);
                ps.setString(8, configJson);
                ps.setString(9, actor);
                ps.executeUpdate();
            }

            auditService.record(orgId, actor, "SOURCE_CREATED", "SOURCE", id,
                    "Registro de fuente " + type + " en " + env, null,
                    "{\"name\":\"" + name + "\",\"type\":\"" + type + "\"}", null);

            return Response.status(Response.Status.CREATED).entity(Map.of(
                    "id", id, "name", name, "connectorType", type, "environment", env, "healthStatus", "REGISTERED"
            )).build();
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
    }

    @POST
    @Path("/{id}/test")
    public Response testConnection(@PathParam("id") String id,
                                   @HeaderParam("X-Nexus-Actor") @DefaultValue("admin@nexus.local") String actor) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT * FROM nx_source WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Response.status(Response.Status.NOT_FOUND).entity(Map.of("error", "Fuente no encontrada")).build();
                }
                String type = rs.getString("connector_type");
                String orgId = rs.getString("org_id");
                JsonNode cfg = objectMapper.readTree(rs.getString("config_json"));
                long t0 = System.currentTimeMillis();
                boolean ok = false;
                String detail = "";

                try {
                    if (Set.of("POSTGRESQL", "ORACLE", "SQLSERVER", "MYSQL", "MARIADB").contains(type)) {
                        if (cfg.path("useControlDb").asBoolean(false)) {
                            ok = c.isValid(3);
                            detail = "Conexion verificada contra base PostgreSQL de demostracion/control";
                        } else {
                            String jdbcUrl = buildJdbcUrl(type, cfg);
                            DriverManager.setLoginTimeout(5);
                            try (Connection ext = DriverManager.getConnection(
                                    jdbcUrl, cfg.path("username").asText(""), cfg.path("password").asText(""))) {
                                ok = ext.isValid(4);
                                detail = "Conexion JDBC exitosa: " + ext.getMetaData().getDatabaseProductName()
                                        + " " + ext.getMetaData().getDatabaseProductVersion();
                            }
                        }
                    } else if (Set.of("REST", "SOAP", "WEBHOOK").contains(type)) {
                        String url = cfg.path("baseUrl").asText("");
                        if (url.isBlank()) {
                            detail = "Falta parametro baseUrl en la configuracion";
                        } else {
                            String allowedHosts = configResource.getValue("security.egress.allowed_hosts", "");
                            URI safeUri = EgressGuard.validateOutboundUrl(url, false, allowedHosts);
                            HttpClient hc = HttpClient.newBuilder()
                                    .version(HttpClient.Version.HTTP_1_1)
                                    .followRedirects(HttpClient.Redirect.NEVER)
                                    .connectTimeout(Duration.ofSeconds(5)).build();
                            HttpRequest req = HttpRequest.newBuilder(safeUri)
                                    .timeout(Duration.ofSeconds(5)).GET().build();
                            HttpResponse<Void> resp = hc.send(req, HttpResponse.BodyHandlers.discarding());
                            ok = resp.statusCode() < 500;
                            detail = "HTTP " + resp.statusCode() + " desde " + safeUri.getHost();
                        }
                    } else if ("FILE".equals(type)) {
                        ok = true;
                        detail = "Conector de archivos estructurados (CSV/JSON/Excel) listo para ingesta";
                    }
                } catch (Exception ex) {
                    ok = false;
                    detail = ex.getMessage();
                }

                long elapsed = System.currentTimeMillis() - t0;
                String status = ok ? "HEALTHY" : "UNREACHABLE";
                try (PreparedStatement upd = c.prepareStatement(
                        "UPDATE nx_source SET health_status = ?, last_tested_at = NOW(), last_error = ? WHERE id = ?")) {
                    upd.setString(1, status);
                    upd.setString(2, ok ? null : detail);
                    upd.setString(3, id);
                    upd.executeUpdate();
                }

                auditService.record(orgId, actor, "SOURCE_TESTED", "SOURCE", id,
                        "Prueba de conectividad: " + status, null,
                        "{\"status\":\"" + status + "\",\"latencyMs\":" + elapsed + "}", null);

                return Response.ok(Map.of(
                        "id", id, "ok", ok, "healthStatus", status,
                        "latencyMs", elapsed, "detail", detail != null ? detail : ""
                )).build();
            }
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
    }

    @DELETE
    @Path("/{id}")
    public Response delete(@PathParam("id") String id,
                           @HeaderParam("X-Nexus-Actor") @DefaultValue("admin@nexus.local") String actor) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("DELETE FROM nx_source WHERE id = ?")) {
            ps.setString(1, id);
            int rows = ps.executeUpdate();
            if (rows == 0) return Response.status(Response.Status.NOT_FOUND).build();
            auditService.record("org-default", actor, "SOURCE_DELETED", "SOURCE", id, "Eliminacion de fuente", null, null, null);
            return Response.ok(Map.of("deleted", true, "id", id)).build();
        } catch (Exception e) {
            return Response.status(Response.Status.CONFLICT)
                    .entity(Map.of("error", "No se puede eliminar: existen APIs o mapeos asociados")).build();
        }
    }

    public static String buildJdbcUrl(String type, JsonNode cfg) {
        if (!cfg.path("jdbcUrl").asText("").isBlank()) {
            return cfg.path("jdbcUrl").asText();
        }
        String host = cfg.path("host").asText("localhost");
        int port = cfg.path("port").asInt(switch (type) {
            case "ORACLE" -> 1521;
            case "SQLSERVER" -> 1433;
            case "MYSQL", "MARIADB" -> 3306;
            default -> 5432;
        });
        String db = cfg.path("database").asText("nexus");
        return switch (type) {
            case "ORACLE" -> "jdbc:oracle:thin:@//" + host + ":" + port + "/" + db;
            case "SQLSERVER" -> "jdbc:sqlserver://" + host + ":" + port + ";databaseName=" + db + ";encrypt=true;trustServerCertificate=true";
            case "MYSQL" -> "jdbc:mysql://" + host + ":" + port + "/" + db;
            case "MARIADB" -> "jdbc:mariadb://" + host + ":" + port + "/" + db;
            default -> "jdbc:postgresql://" + host + ":" + port + "/" + db;
        };
    }

    private Map<String, Object> mapRow(ResultSet rs) throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getString("id"));
        m.put("orgId", rs.getString("org_id"));
        m.put("environment", rs.getString("environment"));
        m.put("name", rs.getString("name"));
        m.put("connectorType", rs.getString("connector_type"));
        m.put("ownerName", rs.getString("owner_name"));
        m.put("purpose", rs.getString("purpose"));
        // Redact password before sending config to UI
        JsonNode cfg = objectMapper.readTree(rs.getString("config_json"));
        Map<String, Object> safeCfg = objectMapper.convertValue(cfg, LinkedHashMap.class);
        if (safeCfg.containsKey("password") && safeCfg.get("password") != null && !safeCfg.get("password").toString().isBlank()) {
            safeCfg.put("password", "********");
        }
        m.put("config", safeCfg);
        m.put("healthStatus", rs.getString("health_status"));
        m.put("lastTestedAt", rs.getTimestamp("last_tested_at") != null ? rs.getTimestamp("last_tested_at").toInstant().toString() : null);
        m.put("lastError", rs.getString("last_error"));
        m.put("createdAt", rs.getTimestamp("created_at").toInstant().toString());
        return m;
    }
}
