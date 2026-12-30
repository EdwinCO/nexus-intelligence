package io.nexusintelligence.m09.analytics;

import tools.jackson.databind.ObjectMapper;
import io.nexusintelligence.m00.licensing.LicensingService;
import io.nexusintelligence.m12.audit.AuditService;
import io.nexusintelligence.m12.audit.SystemConfigResource;
import io.nexusintelligence.security.EgressGuard;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import javax.sql.DataSource;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.*;

@Path("/api/v1/analytics")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class AnalyticsResource {

    @Inject DataSource dataSource;
    @Inject ObjectMapper objectMapper;
    @Inject LicensingService licensingService;
    @Inject SystemConfigResource configResource;
    @Inject AuditService auditService;

    @ConfigProperty(name = "nexus.ai.default-url")
    String defaultAiUrl;

    @GET
    @Path("/dashboard")
    public Response executiveDashboard() {
        Map<String, Object> kpis = new LinkedHashMap<>();
        try (Connection c = dataSource.getConnection()) {
            kpis.put("sourcesTotal", count(c, "SELECT COUNT(*) FROM nx_source"));
            kpis.put("sourcesHealthy", count(c, "SELECT COUNT(*) FROM nx_source WHERE health_status = 'HEALTHY'"));
            kpis.put("assetsDiscovered", count(c, "SELECT COUNT(*) FROM nx_asset"));
            kpis.put("apisTotal", count(c, "SELECT COUNT(*) FROM nx_service_api"));
            kpis.put("apisPublished", count(c, "SELECT COUNT(*) FROM nx_service_api WHERE status = 'PUBLISHED'"));
            kpis.put("apisPendingApproval", count(c, "SELECT COUNT(*) FROM nx_service_api WHERE status = 'PENDING_APPROVAL'"));
            kpis.put("apiCallsTotal", sum(c, "SELECT COALESCE(SUM(call_count),0) FROM nx_service_api"));
            kpis.put("flowsTotal", count(c, "SELECT COUNT(*) FROM nx_flow"));
            kpis.put("conceptsTotal", count(c, "SELECT COUNT(*) FROM nx_canonical_concept"));
            kpis.put("eventsTotal", sum(c, "SELECT COALESCE(SUM(events_total),0) FROM nx_event_channel"));
            kpis.put("dlqTotal", sum(c, "SELECT COALESCE(SUM(dlq_count),0) FROM nx_event_channel"));
            kpis.put("quarantineOpen", count(c, "SELECT COUNT(*) FROM nx_quarantine_record WHERE status = 'OPEN'"));
            kpis.put("pendingTasks", count(c, "SELECT COUNT(*) FROM nx_human_task WHERE status = 'PENDING'"));
            kpis.put("auditEvents", count(c, "SELECT COUNT(*) FROM nx_audit_log"));
            kpis.put("consumersActive", count(c, "SELECT COUNT(*) FROM nx_consumer_app WHERE status = 'ACTIVE'"));
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
        return Response.ok(Map.of(
                "version", configResource.getValue("platform.version", "3.0.0"),
                "license", licensingService.getCurrentStatus(),
                "kpis", kpis
        )).build();
    }

    @GET
    @Path("/lineage")
    public Response lineageGraph() {
        List<Map<String, Object>> nodes = new ArrayList<>();
        List<Map<String, Object>> edges = new ArrayList<>();
        try (Connection c = dataSource.getConnection()) {
            try (PreparedStatement ps = c.prepareStatement("SELECT id, name, connector_type FROM nx_source");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    nodes.add(Map.of("id", rs.getString("id"), "label", rs.getString("name"),
                            "kind", "SOURCE", "meta", rs.getString("connector_type")));
                }
            }
            try (PreparedStatement ps = c.prepareStatement("SELECT id, source_id, name, route_path, status FROM nx_service_api");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String apiId = rs.getString("id");
                    nodes.add(Map.of("id", apiId, "label", rs.getString("name"),
                            "kind", "API", "meta", rs.getString("route_path") + " (" + rs.getString("status") + ")"));
                    edges.add(Map.of("from", rs.getString("source_id"), "to", apiId, "relation", "EXPONE_API"));
                }
            }
            try (PreparedStatement ps = c.prepareStatement("SELECT id, name, status FROM nx_consumer_app");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    nodes.add(Map.of("id", rs.getString("id"), "label", rs.getString("name"),
                            "kind", "CONSUMER", "meta", rs.getString("status")));
                }
            }
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
        return Response.ok(Map.of("nodes", nodes, "edges", edges)).build();
    }

    @GET
    @Path("/consumers")
    public Response listConsumers() {
        List<Map<String, Object>> out = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT id, name, contact_email, purpose, api_key_prefix, status, created_at FROM nx_consumer_app ORDER BY created_at DESC");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", rs.getString("id"));
                m.put("name", rs.getString("name"));
                m.put("contactEmail", rs.getString("contact_email"));
                m.put("purpose", rs.getString("purpose"));
                m.put("apiKeyPrefix", rs.getString("api_key_prefix"));
                m.put("status", rs.getString("status"));
                m.put("createdAt", rs.getTimestamp("created_at").toInstant().toString());
                out.add(m);
            }
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
        return Response.ok(Map.of("items", out)).build();
    }

    @POST
    @Path("/consumers")
    public Response createConsumer(Map<String, String> body,
                                   @HeaderParam("X-Nexus-Actor") @DefaultValue("admin@nexus.local") String actor) {
        try {
            String id = "cns-" + UUID.randomUUID().toString().substring(0, 8);
            String rawKey = "nxk_" + UUID.randomUUID().toString().replace("-", "");
            String prefix = rawKey.substring(0, 12) + "...";
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] h = md.digest(rawKey.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : h) sb.append(String.format("%02x", b));

            try (Connection c = dataSource.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "INSERT INTO nx_consumer_app (id, org_id, name, contact_email, purpose, api_key_hash, api_key_prefix) VALUES (?, 'org-default', ?, ?, ?, ?, ?)")) {
                ps.setString(1, id);
                ps.setString(2, body.getOrDefault("name", "Aplicacion Consumidora"));
                ps.setString(3, body.getOrDefault("contactEmail", actor));
                ps.setString(4, body.getOrDefault("purpose", "Consumo de APIs gobernadas"));
                ps.setString(5, sb.toString());
                ps.setString(6, prefix);
                ps.executeUpdate();
            }
            auditService.record("org-default", actor, "CONSUMER_CREATED", "CONSUMER_APP", id,
                    "Registro de consumidor en Portal M10", null, "{\"prefix\":\"" + prefix + "\"}", null);
            return Response.status(Response.Status.CREATED).entity(Map.of(
                    "id", id, "apiKey", rawKey, "apiKeyPrefix", prefix,
                    "notice", "Guarde esta clave ahora; no volvera a mostrarse completa"
            )).build();
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
    }

    @POST
    @Path("/expert/advise")
    public Response expertAdvise(Map<String, Object> body) {
        String configuredUrl = configResource.getValue("ai.engine.url", defaultAiUrl);
        String allowedHosts = configResource.getValue("security.egress.allowed_hosts", "");
        boolean anonymize = Boolean.parseBoolean(configResource.getValue("ai.anonymize_pii", "true"));

        Map<String, Object> sanitizedBody = new LinkedHashMap<>(body != null ? body : Map.of());
        if (anonymize && sanitizedBody.get("question") instanceof String q) {
            String clean = q
                    .replaceAll("[\\w.%+-]+@[\\w.-]+\\.[a-zA-Z]{2,}", "[EMAIL_ANON]")
                    .replaceAll("\\b\\d{6,15}\\b", "[ID_ANON]");
            sanitizedBody.put("question", clean);
        }

        List<String> candidates = new ArrayList<>();
        if (configuredUrl != null && !configuredUrl.isBlank()) candidates.add(configuredUrl);
        if (defaultAiUrl != null && !defaultAiUrl.isBlank() && !candidates.contains(defaultAiUrl)) candidates.add(defaultAiUrl);

        Exception lastError = null;
        for (String aiUrl : candidates) {
            try {
                URI safeBase = EgressGuard.validateOutboundUrl(aiUrl, true, allowedHosts);
                HttpClient hc = HttpClient.newBuilder()
                        .version(HttpClient.Version.HTTP_1_1)
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .connectTimeout(Duration.ofSeconds(3))
                        .build();
                HttpRequest req = HttpRequest.newBuilder(URI.create(safeBase.toString().replaceAll("/+$", "") + "/api/v1/expert/advise"))
                        .timeout(Duration.ofSeconds(15))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(sanitizedBody)))
                        .build();
                HttpResponse<String> resp = hc.send(req, HttpResponse.BodyHandlers.ofString());
                return Response.status(resp.statusCode()).entity(resp.body()).type(MediaType.APPLICATION_JSON).build();
            } catch (Exception e) {
                lastError = e;
            }
        }
        return Response.ok(Map.of(
                "engine", "FALLBACK_SYMBOLIC",
                "warning", "Motor nexus-ai no accesible: " + (lastError != null ? lastError.getMessage() : ""),
                "recommendations", List.of(
                        "Verifique que el contenedor nexus-ai este en ejecucion",
                        "Use el Wizard No-Code de API Factory para exponer vistas autorizadas con proyeccion explicita"
                )
        )).build();
    }

    private long count(Connection c, String sql) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getLong(1) : 0;
        }
    }

    private long sum(Connection c, String sql) throws Exception {
        return count(c, sql);
    }
}
