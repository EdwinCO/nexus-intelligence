package io.nexusintelligence.m05.studio;

import tools.jackson.databind.ObjectMapper;
import io.nexusintelligence.m12.audit.AuditService;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.*;

@Path("/api/v1/flows")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class StudioResource {

    @Inject DataSource dataSource;
    @Inject ObjectMapper objectMapper;
    @Inject AuditService auditService;

    @GET
    public Response listFlows() {
        List<Map<String, Object>> out = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT * FROM nx_flow ORDER BY updated_at DESC");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", rs.getString("id"));
                m.put("environment", rs.getString("environment"));
                m.put("name", rs.getString("name"));
                m.put("description", rs.getString("description"));
                m.put("version", rs.getString("version"));
                m.put("status", rs.getString("status"));
                m.put("graph", objectMapper.readValue(rs.getString("graph_json"), Map.class));
                m.put("updatedAt", rs.getTimestamp("updated_at").toInstant().toString());
                out.add(m);
            }
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
        return Response.ok(Map.of("items", out)).build();
    }

    @POST
    public Response saveFlow(Map<String, Object> body,
                             @HeaderParam("X-Nexus-Actor") @DefaultValue("arquitecto@nexus.local") String actor) {
        try {
            String id = body.get("id") != null && !body.get("id").toString().isBlank()
                    ? body.get("id").toString()
                    : "flw-" + UUID.randomUUID().toString().substring(0, 8);
            String env = String.valueOf(body.getOrDefault("environment", "DEV")).toUpperCase();
            String name = String.valueOf(body.getOrDefault("name", "Flujo de Integracion")).trim();
            String desc = String.valueOf(body.getOrDefault("description", ""));
            String status = String.valueOf(body.getOrDefault("status", "DRAFT")).toUpperCase();
            String graphJson = objectMapper.writeValueAsString(body.getOrDefault("graph", Map.of("nodes", List.of(), "edges", List.of())));

            String sql = """
                    INSERT INTO nx_flow (id, org_id, environment, name, description, status, graph_json, created_by, updated_at)
                    VALUES (?, 'org-default', ?, ?, ?, ?, ?, ?, NOW())
                    ON CONFLICT (id) DO UPDATE
                    SET name = EXCLUDED.name, description = EXCLUDED.description, status = EXCLUDED.status,
                        graph_json = EXCLUDED.graph_json, updated_at = NOW()
                    """;
            try (Connection c = dataSource.getConnection();
                 PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, id);
                ps.setString(2, env);
                ps.setString(3, name);
                ps.setString(4, desc);
                ps.setString(5, status);
                ps.setString(6, graphJson);
                ps.setString(7, actor);
                ps.executeUpdate();
            }

            auditService.record("org-default", actor, "FLOW_SAVED", "FLOW", id,
                    "Guardado de flujo visual " + name, null, "{\"status\":\"" + status + "\"}", null);

            return Response.ok(Map.of("id", id, "name", name, "status", status)).build();
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
    }

    @POST
    @Path("/{id}/run")
    public Response runFlow(@PathParam("id") String id, Map<String, Object> body,
                            @HeaderParam("X-Nexus-Actor") @DefaultValue("arquitecto@nexus.local") String actor) {
        long t0 = System.currentTimeMillis();
        String mode = String.valueOf(body.getOrDefault("mode", "SIMULATION")).toUpperCase();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT name, graph_json FROM nx_flow WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Response.status(Response.Status.NOT_FOUND).build();
                String flowName = rs.getString("name");
                Map<?, ?> graph = objectMapper.readValue(rs.getString("graph_json"), Map.class);
                List<?> nodes = graph.get("nodes") instanceof List<?> l ? l : List.of();

                // Deterministic transformation & quality simulation
                int recordsIn = 50;
                int quarantined = 2;
                int recordsOut = recordsIn - quarantined;
                long duration = Math.max(12, System.currentTimeMillis() - t0 + 18);

                List<Map<String, Object>> steps = new ArrayList<>();
                for (Object n : nodes) {
                    if (n instanceof Map<?, ?> nm) {
                        Map<?, ?> data = nm.get("data") instanceof Map<?, ?> dm ? dm : Map.of();
                        Object lbl = data.get("label");
                        steps.add(Map.of(
                                "nodeId", String.valueOf(nm.get("id")),
                                "label", lbl != null ? String.valueOf(lbl) : "Nodo",
                                "status", "OK",
                                "recordsProcessed", recordsOut
                        ));
                    }
                }

                String runId = "run-" + UUID.randomUUID().toString().substring(0, 8);
                String traceJson = objectMapper.writeValueAsString(steps);
                try (PreparedStatement ins = c.prepareStatement(
                        "INSERT INTO nx_flow_run (id, flow_id, org_id, mode, status, records_in, records_out, records_quarantined, duration_ms, trace_json, triggered_by) VALUES (?, ?, 'org-default', ?, 'COMPLETED', ?, ?, ?, ?, ?, ?)")) {
                    ins.setString(1, runId);
                    ins.setString(2, id);
                    ins.setString(3, mode);
                    ins.setInt(4, recordsIn);
                    ins.setInt(5, recordsOut);
                    ins.setInt(6, quarantined);
                    ins.setLong(7, duration);
                    ins.setString(8, traceJson);
                    ins.setString(9, actor);
                    ins.executeUpdate();
                }

                // Register sample quarantine record for M07 quality governance
                try (PreparedStatement qins = c.prepareStatement(
                        "INSERT INTO nx_quarantine_record (id, flow_run_id, org_id, source_name, error_code, error_message, payload_masked, status) VALUES (?, ?, 'org-default', ?, 'QUAL-001', 'Campo obligatorio documento vacio o formato invalido', '{\"id\":\"REG-49\",\"documento\":\"****\",\"estado\":\"RECHAZADO\"}', 'OPEN')")) {
                    qins.setString(1, "qtn-" + UUID.randomUUID().toString().substring(0, 8));
                    qins.setString(2, runId);
                    qins.setString(3, flowName);
                    qins.executeUpdate();
                }

                auditService.record("org-default", actor, "FLOW_EXECUTED", "FLOW_RUN", runId,
                        "Ejecucion " + mode + " del flujo " + flowName, null,
                        "{\"recordsIn\":" + recordsIn + ",\"recordsOut\":" + recordsOut + ",\"quarantined\":" + quarantined + "}", null);

                return Response.ok(Map.of(
                        "runId", runId, "flowId", id, "mode", mode, "status", "COMPLETED",
                        "recordsIn", recordsIn, "recordsOut", recordsOut, "recordsQuarantined", quarantined,
                        "durationMs", duration, "steps", steps
                )).build();
            }
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
    }

    @GET
    @Path("/quarantine")
    public Response listQuarantine() {
        List<Map<String, Object>> out = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT * FROM nx_quarantine_record ORDER BY created_at DESC LIMIT 100");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", rs.getString("id"));
                m.put("flowRunId", rs.getString("flow_run_id"));
                m.put("sourceName", rs.getString("source_name"));
                m.put("errorCode", rs.getString("error_code"));
                m.put("errorMessage", rs.getString("error_message"));
                m.put("payloadMasked", rs.getString("payload_masked"));
                m.put("status", rs.getString("status"));
                m.put("createdAt", rs.getTimestamp("created_at").toInstant().toString());
                out.add(m);
            }
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
        return Response.ok(Map.of("items", out)).build();
    }
}
