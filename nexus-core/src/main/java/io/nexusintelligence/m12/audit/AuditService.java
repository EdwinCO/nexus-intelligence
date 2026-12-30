package io.nexusintelligence.m12.audit;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@ApplicationScoped
public class AuditService {

    @Inject
    DataSource dataSource;

    public void record(String orgId, String actor, String action, String entityType,
                       String entityId, String reason, String beforeJson, String afterJson,
                       String correlationId) {
        String sql = """
                INSERT INTO nx_audit_log
                (org_id, actor, action, entity_type, entity_id, reason, before_json, after_json, correlation_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, orgId != null ? orgId : "org-default");
            ps.setString(2, actor != null && !actor.isBlank() ? actor : "system");
            ps.setString(3, action);
            ps.setString(4, entityType);
            ps.setString(5, entityId);
            ps.setString(6, reason);
            ps.setString(7, beforeJson);
            ps.setString(8, afterJson);
            ps.setString(9, correlationId != null ? correlationId : UUID.randomUUID().toString());
            ps.executeUpdate();
        } catch (Exception e) {
            throw new RuntimeException("Error registrando auditoria inmutable: " + e.getMessage(), e);
        }
    }

    public List<Map<String, Object>> listRecent(int limit, String entityType) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        String sql = entityType != null && !entityType.isBlank()
                ? "SELECT * FROM nx_audit_log WHERE entity_type = ? ORDER BY created_at DESC LIMIT ?"
                : "SELECT * FROM nx_audit_log ORDER BY created_at DESC LIMIT ?";
        List<Map<String, Object>> out = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            if (entityType != null && !entityType.isBlank()) {
                ps.setString(1, entityType);
                ps.setInt(2, safeLimit);
            } else {
                ps.setInt(1, safeLimit);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getLong("id"));
                    row.put("orgId", rs.getString("org_id"));
                    row.put("actor", rs.getString("actor"));
                    row.put("action", rs.getString("action"));
                    row.put("entityType", rs.getString("entity_type"));
                    row.put("entityId", rs.getString("entity_id"));
                    row.put("reason", rs.getString("reason"));
                    row.put("beforeJson", rs.getString("before_json"));
                    row.put("afterJson", rs.getString("after_json"));
                    row.put("correlationId", rs.getString("correlation_id"));
                    row.put("createdAt", rs.getTimestamp("created_at").toInstant().toString());
                    out.add(row);
                }
            }
        } catch (Exception e) {
            throw new RuntimeException("Error consultando auditoria: " + e.getMessage(), e);
        }
        return out;
    }
}
