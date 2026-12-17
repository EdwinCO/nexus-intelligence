package io.nexusintelligence.m08.processes;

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
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Path("/api/v1/processes")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class ProcessResource {

    @Inject DataSource dataSource;
    @Inject ObjectMapper objectMapper;
    @Inject AuditService auditService;

    @GET
    public Response listProcesses() {
        List<Map<String, Object>> out = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT * FROM nx_process_definition ORDER BY created_at DESC");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", rs.getString("id"));
                m.put("name", rs.getString("name"));
                m.put("triggerType", rs.getString("trigger_type"));
                m.put("slaHours", rs.getInt("sla_hours"));
                m.put("status", rs.getString("status"));
                m.put("steps", objectMapper.readValue(rs.getString("steps_json"), List.class));
                m.put("createdAt", rs.getTimestamp("created_at").toInstant().toString());
                out.add(m);
            }
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
        return Response.ok(Map.of("items", out)).build();
    }

    @POST
    public Response createProcess(Map<String, Object> body,
                                  @HeaderParam("X-Nexus-Actor") @DefaultValue("arquitecto@nexus.local") String actor) {
        try {
            String id = "prc-" + UUID.randomUUID().toString().substring(0, 8);
            String name = String.valueOf(body.getOrDefault("name", "Proceso Orquestado")).trim();
            String trigger = String.valueOf(body.getOrDefault("triggerType", "EVENT")).toUpperCase();
            int slaHours = Integer.parseInt(String.valueOf(body.getOrDefault("slaHours", "24")));
            String stepsJson = objectMapper.writeValueAsString(body.getOrDefault("steps", List.of(
                    Map.of("step", 1, "name", "Validar evento de entrada", "type", "AUTO"),
                    Map.of("step", 2, "name", "Revision por responsable de datos", "type", "HUMAN_TASK"),
                    Map.of("step", 3, "name", "Sincronizar destino con compensacion Saga", "type", "SAGA_ACTION")
            )));
            try (Connection c = dataSource.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "INSERT INTO nx_process_definition (id, org_id, name, trigger_type, steps_json, sla_hours) VALUES (?, 'org-default', ?, ?, ?, ?)")) {
                ps.setString(1, id);
                ps.setString(2, name);
                ps.setString(3, trigger);
                ps.setString(4, stepsJson);
                ps.setInt(5, slaHours);
                ps.executeUpdate();
            }
            auditService.record("org-default", actor, "PROCESS_CREATED", "PROCESS", id,
                    "Definicion de proceso " + name, null, stepsJson, null);
            return Response.status(Response.Status.CREATED).entity(Map.of("id", id, "name", name)).build();
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
    }

    @GET
    @Path("/tasks")
    public Response listTasks() {
        List<Map<String, Object>> out = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT * FROM nx_human_task ORDER BY created_at DESC LIMIT 100");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", rs.getString("id"));
                m.put("processId", rs.getString("process_id"));
                m.put("title", rs.getString("title"));
                m.put("description", rs.getString("description"));
                m.put("assignedRole", rs.getString("assigned_role"));
                m.put("status", rs.getString("status"));
                m.put("dueAt", rs.getTimestamp("due_at") != null ? rs.getTimestamp("due_at").toInstant().toString() : null);
                m.put("decisionBy", rs.getString("decision_by"));
                m.put("decisionNote", rs.getString("decision_note"));
                m.put("createdAt", rs.getTimestamp("created_at").toInstant().toString());
                out.add(m);
            }
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
        return Response.ok(Map.of("items", out)).build();
    }

    @POST
    @Path("/tasks")
    public Response createTask(Map<String, Object> body,
                               @HeaderParam("X-Nexus-Actor") @DefaultValue("admin@nexus.local") String actor) {
        try {
            String id = "tsk-" + UUID.randomUUID().toString().substring(0, 8);
            String title = String.valueOf(body.getOrDefault("title", "Aprobacion de intercambio"));
            String desc = String.valueOf(body.getOrDefault("description", ""));
            String role = String.valueOf(body.getOrDefault("assignedRole", "STEWARD")).toUpperCase();
            int slaHours = Integer.parseInt(String.valueOf(body.getOrDefault("slaHours", "24")));
            Timestamp due = Timestamp.from(Instant.now().plus(slaHours, ChronoUnit.HOURS));
            try (Connection c = dataSource.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "INSERT INTO nx_human_task (id, org_id, title, description, assigned_role, due_at) VALUES (?, 'org-default', ?, ?, ?, ?)")) {
                ps.setString(1, id);
                ps.setString(2, title);
                ps.setString(3, desc);
                ps.setString(4, role);
                ps.setTimestamp(5, due);
                ps.executeUpdate();
            }
            auditService.record("org-default", actor, "TASK_CREATED", "HUMAN_TASK", id, title, null, null, null);
            return Response.status(Response.Status.CREATED).entity(Map.of("id", id, "status", "PENDING")).build();
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
    }

    @POST
    @Path("/tasks/{id}/decide")
    public Response decideTask(@PathParam("id") String id, Map<String, String> body,
                               @HeaderParam("X-Nexus-Actor") @DefaultValue("steward@nexus.local") String actor) {
        String decision = body.getOrDefault("decision", "APPROVED").toUpperCase();
        String note = body.getOrDefault("note", "");
        if (!Set.of("APPROVED", "REJECTED").contains(decision)) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("error", "Decision invalida")).build();
        }
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE nx_human_task SET status = ?, decision_by = ?, decision_note = ? WHERE id = ?")) {
            ps.setString(1, decision);
            ps.setString(2, actor);
            ps.setString(3, note);
            ps.setString(4, id);
            if (ps.executeUpdate() == 0) return Response.status(Response.Status.NOT_FOUND).build();
            auditService.record("org-default", actor, "TASK_DECIDED", "HUMAN_TASK", id,
                    "Decision " + decision + ": " + note, null, "{\"status\":\"" + decision + "\"}", null);
            return Response.ok(Map.of("id", id, "status", decision)).build();
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
    }
}
