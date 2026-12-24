package io.nexusintelligence.m04.semantic;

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

@Path("/api/v1/semantic")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class SemanticResource {

    @Inject DataSource dataSource;
    @Inject ObjectMapper objectMapper;
    @Inject AuditService auditService;

    @GET
    @Path("/concepts")
    public Response listConcepts() {
        List<Map<String, Object>> out = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT * FROM nx_canonical_concept ORDER BY created_at DESC");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", rs.getString("id"));
                m.put("domain", rs.getString("domain"));
                m.put("name", rs.getString("name"));
                m.put("description", rs.getString("description"));
                m.put("ownerName", rs.getString("owner_name"));
                m.put("version", rs.getString("version"));
                m.put("attributes", objectMapper.readValue(rs.getString("attributes_json"), List.class));
                m.put("createdAt", rs.getTimestamp("created_at").toInstant().toString());
                out.add(m);
            }
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
        return Response.ok(Map.of("items", out)).build();
    }

    @POST
    @Path("/concepts")
    public Response createConcept(Map<String, Object> body,
                                  @HeaderParam("X-Nexus-Actor") @DefaultValue("steward@nexus.local") String actor) {
        try {
            String id = "cnc-" + UUID.randomUUID().toString().substring(0, 8);
            String domain = String.valueOf(body.getOrDefault("domain", "GENERAL"));
            String name = String.valueOf(body.getOrDefault("name", "")).trim();
            String desc = String.valueOf(body.getOrDefault("description", ""));
            String attrsJson = objectMapper.writeValueAsString(body.getOrDefault("attributes", List.of()));

            try (Connection c = dataSource.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "INSERT INTO nx_canonical_concept (id, org_id, domain, name, description, owner_name, attributes_json) VALUES (?, 'org-default', ?, ?, ?, ?, ?)")) {
                ps.setString(1, id);
                ps.setString(2, domain);
                ps.setString(3, name);
                ps.setString(4, desc);
                ps.setString(5, actor);
                ps.setString(6, attrsJson);
                ps.executeUpdate();
            }
            auditService.record("org-default", actor, "CONCEPT_CREATED", "CANONICAL_CONCEPT", id,
                    "Nuevo concepto canonico " + name, null, attrsJson, null);
            return Response.status(Response.Status.CREATED).entity(Map.of("id", id, "name", name, "domain", domain)).build();
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
    }

    @GET
    @Path("/mappings")
    public Response listMappings() {
        List<Map<String, Object>> out = new ArrayList<>();
        String sql = """
                SELECT m.*, c.name AS concept_name, s.name AS source_name
                FROM nx_semantic_mapping m
                JOIN nx_canonical_concept c ON c.id = m.concept_id
                JOIN nx_source s ON s.id = m.source_id
                ORDER BY m.created_at DESC
                """;
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", rs.getString("id"));
                m.put("conceptId", rs.getString("concept_id"));
                m.put("conceptName", rs.getString("concept_name"));
                m.put("sourceId", rs.getString("source_id"));
                m.put("sourceName", rs.getString("source_name"));
                m.put("assetName", rs.getString("asset_name"));
                m.put("mappings", objectMapper.readValue(rs.getString("mappings_json"), List.class));
                m.put("confidence", rs.getDouble("confidence"));
                m.put("origin", rs.getString("origin"));
                m.put("status", rs.getString("status"));
                m.put("approvedBy", rs.getString("approved_by"));
                m.put("createdAt", rs.getTimestamp("created_at").toInstant().toString());
                out.add(m);
            }
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
        return Response.ok(Map.of("items", out)).build();
    }

    @POST
    @Path("/mappings")
    public Response createMapping(Map<String, Object> body,
                                  @HeaderParam("X-Nexus-Actor") @DefaultValue("steward@nexus.local") String actor) {
        try {
            String id = "map-" + UUID.randomUUID().toString().substring(0, 8);
            String conceptId = String.valueOf(body.get("conceptId"));
            String sourceId = String.valueOf(body.get("sourceId"));
            String assetName = String.valueOf(body.getOrDefault("assetName", ""));
            String mappingsJson = objectMapper.writeValueAsString(body.getOrDefault("mappings", List.of()));
            double confidence = Double.parseDouble(String.valueOf(body.getOrDefault("confidence", "0.95")));
            String origin = String.valueOf(body.getOrDefault("origin", "SYMBOLIC_EXPERT"));

            try (Connection c = dataSource.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "INSERT INTO nx_semantic_mapping (id, org_id, concept_id, source_id, asset_name, mappings_json, confidence, origin, status) VALUES (?, 'org-default', ?, ?, ?, ?, ?, ?, 'PROPOSED')")) {
                ps.setString(1, id);
                ps.setString(2, conceptId);
                ps.setString(3, sourceId);
                ps.setString(4, assetName);
                ps.setString(5, mappingsJson);
                ps.setDouble(6, confidence);
                ps.setString(7, origin);
                ps.executeUpdate();
            }
            auditService.record("org-default", actor, "MAPPING_CREATED", "SEMANTIC_MAPPING", id,
                    "Propuesta de homologacion semantica (" + origin + ")", null, mappingsJson, null);
            return Response.status(Response.Status.CREATED).entity(Map.of("id", id, "status", "PROPOSED")).build();
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
    }

    @POST
    @Path("/mappings/{id}/approve")
    public Response approveMapping(@PathParam("id") String id,
                                   @HeaderParam("X-Nexus-Actor") @DefaultValue("steward@nexus.local") String actor) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE nx_semantic_mapping SET status = 'APPROVED', approved_by = ? WHERE id = ?")) {
            ps.setString(1, actor);
            ps.setString(2, id);
            if (ps.executeUpdate() == 0) return Response.status(Response.Status.NOT_FOUND).build();
            auditService.record("org-default", actor, "MAPPING_APPROVED", "SEMANTIC_MAPPING", id,
                    "Aprobacion por Data Steward", null, "{\"status\":\"APPROVED\"}", null);
            return Response.ok(Map.of("id", id, "status", "APPROVED")).build();
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
    }
}
