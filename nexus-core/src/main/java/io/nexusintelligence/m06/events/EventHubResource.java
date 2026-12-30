package io.nexusintelligence.m06.events;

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

@Path("/api/v1/events")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class EventHubResource {

    @Inject DataSource dataSource;
    @Inject ObjectMapper objectMapper;
    @Inject AuditService auditService;

    @GET
    @Path("/channels")
    public Response listChannels() {
        List<Map<String, Object>> out = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT * FROM nx_event_channel ORDER BY created_at DESC");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", rs.getString("id"));
                m.put("name", rs.getString("name"));
                m.put("channelType", rs.getString("channel_type"));
                m.put("schemaVersion", rs.getString("schema_version"));
                m.put("status", rs.getString("status"));
                m.put("eventsTotal", rs.getLong("events_total"));
                m.put("dlqCount", rs.getLong("dlq_count"));
                m.put("webhookUrl", "/api/v1/events/channels/" + rs.getString("id") + "/ingest");
                m.put("createdAt", rs.getTimestamp("created_at").toInstant().toString());
                out.add(m);
            }
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
        return Response.ok(Map.of("items", out)).build();
    }

    @POST
    @Path("/channels")
    public Response createChannel(Map<String, Object> body,
                                  @HeaderParam("X-Nexus-Actor") @DefaultValue("admin@nexus.local") String actor) {
        try {
            String id = "chn-" + UUID.randomUUID().toString().substring(0, 8);
            String name = String.valueOf(body.getOrDefault("name", "canal-eventos")).trim();
            String type = String.valueOf(body.getOrDefault("channelType", "WEBHOOK")).toUpperCase();
            try (Connection c = dataSource.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "INSERT INTO nx_event_channel (id, org_id, name, channel_type) VALUES (?, 'org-default', ?, ?)")) {
                ps.setString(1, id);
                ps.setString(2, name);
                ps.setString(3, type);
                ps.executeUpdate();
            }
            auditService.record("org-default", actor, "EVENT_CHANNEL_CREATED", "EVENT_CHANNEL", id,
                    "Alta de canal de eventos " + name, null, "{\"type\":\"" + type + "\"}", null);
            return Response.status(Response.Status.CREATED).entity(Map.of(
                    "id", id, "name", name, "channelType", type,
                    "webhookUrl", "/api/v1/events/channels/" + id + "/ingest"
            )).build();
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
    }

    @POST
    @Path("/channels/{id}/ingest")
    public Response ingestEvent(@PathParam("id") String channelId, Map<String, Object> payload,
                                @HeaderParam("X-Correlation-Id") String corrHeader) {
        String corr = corrHeader != null && !corrHeader.isBlank() ? corrHeader : UUID.randomUUID().toString();
        String eventId = "evt-" + UUID.randomUUID().toString().substring(0, 8);
        String eventType = String.valueOf(payload.getOrDefault("type", "nexus.event.ingested"));
        boolean simulateDlq = Boolean.TRUE.equals(payload.get("simulateFailure"));
        String status = simulateDlq ? "DLQ" : "DELIVERED";
        try (Connection c = dataSource.getConnection()) {
            try (PreparedStatement ins = c.prepareStatement(
                    "INSERT INTO nx_event_log (id, channel_id, org_id, event_type, correlation_id, status, payload_json, error_message) VALUES (?, ?, 'org-default', ?, ?, ?, ?, ?)")) {
                ins.setString(1, eventId);
                ins.setString(2, channelId);
                ins.setString(3, eventType);
                ins.setString(4, corr);
                ins.setString(5, status);
                ins.setString(6, objectMapper.writeValueAsString(payload));
                ins.setString(7, simulateDlq ? "Destino temporalmente no disponible — enviado a DLQ" : null);
                ins.executeUpdate();
            }
            try (PreparedStatement upd = c.prepareStatement(
                    "UPDATE nx_event_channel SET events_total = events_total + 1, dlq_count = dlq_count + ? WHERE id = ?")) {
                upd.setInt(1, simulateDlq ? 1 : 0);
                upd.setString(2, channelId);
                upd.executeUpdate();
            }
            return Response.accepted(Map.of("eventId", eventId, "correlationId", corr, "status", status)).build();
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
    }

    @GET
    @Path("/logs")
    public Response listLogs() {
        List<Map<String, Object>> out = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT * FROM nx_event_log ORDER BY created_at DESC LIMIT 100");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", rs.getString("id"));
                m.put("channelId", rs.getString("channel_id"));
                m.put("eventType", rs.getString("event_type"));
                m.put("correlationId", rs.getString("correlation_id"));
                m.put("status", rs.getString("status"));
                m.put("errorMessage", rs.getString("error_message"));
                m.put("createdAt", rs.getTimestamp("created_at").toInstant().toString());
                out.add(m);
            }
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
        return Response.ok(Map.of("items", out)).build();
    }

    @POST
    @Path("/logs/{id}/replay")
    public Response replay(@PathParam("id") String eventId,
                           @HeaderParam("X-Nexus-Actor") @DefaultValue("admin@nexus.local") String actor) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("UPDATE nx_event_log SET status = 'REPLAYED', error_message = NULL WHERE id = ?")) {
            ps.setString(1, eventId);
            if (ps.executeUpdate() == 0) return Response.status(Response.Status.NOT_FOUND).build();
            auditService.record("org-default", actor, "EVENT_REPLAYED", "EVENT_LOG", eventId,
                    "Replay autorizado desde DLQ", null, "{\"status\":\"REPLAYED\"}", null);
            return Response.ok(Map.of("id", eventId, "status", "REPLAYED")).build();
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
    }
}
