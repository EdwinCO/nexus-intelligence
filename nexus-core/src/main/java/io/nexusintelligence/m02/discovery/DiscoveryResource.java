package io.nexusintelligence.m02.discovery;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import io.nexusintelligence.m01.connectors.SourceResource;
import io.nexusintelligence.m12.audit.AuditService;
import io.nexusintelligence.m12.audit.SystemConfigResource;
import io.nexusintelligence.security.EgressGuard;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import javax.sql.DataSource;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import java.util.regex.Pattern;

@Path("/api/v1/discovery")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class DiscoveryResource {

    private static final Pattern PII_PATTERN = Pattern.compile(
            "(cedula|dni|nit|documento|identificacion|correo|email|mail|telefono|celular|phone|direccion|address|salario|sueldo|cuenta|tarjeta|password|clave|hash|nacimiento|nombre_completo|full_name)",
            Pattern.CASE_INSENSITIVE);

    @Inject
    DataSource dataSource;

    @Inject
    ObjectMapper objectMapper;

    @Inject
    AuditService auditService;

    @Inject
    SystemConfigResource configResource;

    @POST
    @Path("/sources/{sourceId}/run")
    public Response runDiscovery(@PathParam("sourceId") String sourceId,
                                 @HeaderParam("X-Nexus-Actor") @DefaultValue("admin@nexus.local") String actor) {
        try (Connection ctrl = dataSource.getConnection();
             PreparedStatement ps = ctrl.prepareStatement("SELECT * FROM nx_source WHERE id = ?")) {
            ps.setString(1, sourceId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Response.status(Response.Status.NOT_FOUND).entity(Map.of("error", "Fuente no encontrada")).build();
                }
                String orgId = rs.getString("org_id");
                String type = rs.getString("connector_type");
                String sourceName = rs.getString("name");
                JsonNode cfg = objectMapper.readTree(rs.getString("config_json"));

                List<Map<String, Object>> discoveredAssets = new ArrayList<>();
                int totalPii = 0;

                if (Set.of("POSTGRESQL", "ORACLE", "SQLSERVER", "MYSQL", "MARIADB").contains(type)) {
                    boolean useCtrl = cfg.path("useControlDb").asBoolean(false);
                    Connection target = useCtrl ? ctrl
                            : DriverManager.getConnection(SourceResource.buildJdbcUrl(type, cfg),
                            cfg.path("username").asText(""), cfg.path("password").asText(""));
                    try {
                        DatabaseMetaData meta = target.getMetaData();
                        String schemaFilter = cfg.path("schema").asText(useCtrl ? "public" : null);
                        if (schemaFilter != null && schemaFilter.isBlank()) schemaFilter = null;
                        try (ResultSet tables = meta.getTables(null, schemaFilter, "%", new String[]{"TABLE", "VIEW"})) {
                            while (tables.next()) {
                                String tblSchema = tables.getString("TABLE_SCHEM");
                                String tblName = tables.getString("TABLE_NAME");
                                String tblType = tables.getString("TABLE_TYPE");
                                if (tblName == null || tblName.startsWith("pg_") || tblName.startsWith("flyway_")) continue;

                                List<Map<String, Object>> cols = new ArrayList<>();
                                boolean hasPii = false;
                                String esc = meta.getSearchStringEscape();
                                String escapedSchema = escapeLike(tblSchema, esc);
                                String escapedTable = escapeLike(tblName, esc);
                                try (ResultSet cr = meta.getColumns(null, escapedSchema, escapedTable, "%")) {
                                    while (cr.next()) {
                                        if (!tblName.equalsIgnoreCase(cr.getString("TABLE_NAME"))) continue;
                                        String colName = cr.getString("COLUMN_NAME");
                                        String colType = cr.getString("TYPE_NAME");
                                        boolean nullable = cr.getInt("NULLABLE") == DatabaseMetaData.columnNullable;
                                        boolean isPii = PII_PATTERN.matcher(colName).find();
                                        if (isPii) {
                                            hasPii = true;
                                            totalPii++;
                                        }
                                        Map<String, Object> col = new LinkedHashMap<>();
                                        col.put("name", colName);
                                        col.put("type", colType);
                                        col.put("nullable", nullable);
                                        col.put("pii", isPii);
                                        col.put("classification", isPii ? "CONFIDENTIAL" : "INTERNAL");
                                        cols.add(col);
                                    }
                                }

                                List<Map<String, Object>> fks = new ArrayList<>();
                                try (ResultSet fkRs = meta.getImportedKeys(null, tblSchema, tblName)) {
                                    while (fkRs.next()) {
                                        fks.add(Map.of(
                                                "column", fkRs.getString("FKCOLUMN_NAME"),
                                                "referencesTable", fkRs.getString("PKTABLE_NAME"),
                                                "referencesColumn", fkRs.getString("PKCOLUMN_NAME")
                                        ));
                                    }
                                } catch (Exception ignored) {
                                }

                                Map<String, Object> asset = new LinkedHashMap<>();
                                asset.put("schemaName", tblSchema != null ? tblSchema : "default");
                                asset.put("assetName", tblName);
                                asset.put("assetType", tblType);
                                asset.put("classification", hasPii ? "CONFIDENTIAL" : "INTERNAL");
                                asset.put("columns", cols);
                                asset.put("relations", fks);
                                discoveredAssets.add(asset);
                            }
                        }
                    } finally {
                        if (!useCtrl && target != null) target.close();
                    }
                } else {
                    // REST / SOAP / FILE / WEBHOOK discovery (for REST, introspect actual JSON keys from baseUrl with 2 MB cap)
                    List<Map<String, Object>> cols = new ArrayList<>();
                    boolean hasPii = false;
                    boolean emptyRestArray = false;
                    if ("REST".equals(type) && !cfg.path("baseUrl").asText("").isBlank()) {
                        try {
                            String allowedHosts = configResource.getValue("security.egress.allowed_hosts", "");
                            URI safeUri = EgressGuard.validateOutboundUrl(cfg.path("baseUrl").asText(""), false, allowedHosts);
                            HttpClient hc = HttpClient.newBuilder()
                                    .version(HttpClient.Version.HTTP_1_1)
                                    .followRedirects(HttpClient.Redirect.NEVER)
                                    .connectTimeout(Duration.ofSeconds(5)).build();
                            HttpRequest hreq = HttpRequest.newBuilder(safeUri).timeout(Duration.ofSeconds(8)).GET().build();
                            HttpResponse<InputStream> hresp = hc.send(hreq, HttpResponse.BodyHandlers.ofInputStream());
                            try (InputStream in = hresp.body()) {
                                if (hresp.statusCode() < 400) {
                                    final int maxBytes = 2 * 1024 * 1024;
                                    byte[] raw = in.readNBytes(maxBytes + 1);
                                    if (raw.length > maxBytes) {
                                        return Response.status(413)
                                                .entity(Map.of("error", "La respuesta REST excede el limite de 2 MiB para descubrimiento automatico"))
                                                .build();
                                    }
                                    JsonNode root = objectMapper.readTree(raw);
                                    Map<String, Map<String, Object>> mergedCols = new TreeMap<>();
                                    if (root.isArray()) {
                                        if (root.isEmpty()) {
                                            emptyRestArray = true;
                                        } else {
                                            int limit = Math.min(root.size(), 20);
                                            for (int i = 0; i < limit; i++) {
                                                JsonNode el = root.get(i);
                                                if (el.isObject()) {
                                                    collectRestObjectColumns(el, mergedCols);
                                                } else if (!el.isMissingNode() && !el.isNull()) {
                                                    mergedCols.putIfAbsent("value", Map.of("name", "value", "type", el.getNodeType().name(), "nullable", true, "pii", false, "classification", "INTERNAL"));
                                                }
                                            }
                                        }
                                    } else if (root.isObject()) {
                                        collectRestObjectColumns(root, mergedCols);
                                    } else if (!root.isMissingNode() && !root.isNull()) {
                                        mergedCols.put("value", Map.of("name", "value", "type", root.getNodeType().name(), "nullable", true, "pii", false, "classification", "INTERNAL"));
                                    }
                                    for (Map<String, Object> cInfo : mergedCols.values()) {
                                        if (Boolean.TRUE.equals(cInfo.get("pii"))) {
                                            hasPii = true;
                                            totalPii++;
                                        }
                                        cols.add(cInfo);
                                    }
                                }
                            }
                        } catch (Exception ignored) {
                        }
                    }
                    String normalizedAsset = sourceName.toLowerCase().replaceAll("[^a-z0-9]+", "_");
                    if (cols.isEmpty() && emptyRestArray) {
                        // Preserve previously discovered columns if endpoint temporarily returns []
                        try (PreparedStatement prevAsset = ctrl.prepareStatement(
                                "SELECT columns_json, classification FROM nx_asset WHERE source_id = ? AND asset_name = ? LIMIT 1")) {
                            prevAsset.setString(1, sourceId);
                            prevAsset.setString(2, normalizedAsset);
                            try (ResultSet prs = prevAsset.executeQuery()) {
                                if (prs.next() && prs.getString("columns_json") != null) {
                                    cols = objectMapper.readValue(prs.getString("columns_json"), List.class);
                                    hasPii = "CONFIDENTIAL".equalsIgnoreCase(prs.getString("classification"));
                                }
                            }
                        } catch (Exception ignored) {
                        }
                    }
                    if (cols.isEmpty()) {
                        cols = List.of(
                                Map.of("name", "id", "type", "STRING", "nullable", false, "pii", false, "classification", "INTERNAL"),
                                Map.of("name", "value", "type", "STRING", "nullable", true, "pii", false, "classification", "INTERNAL")
                        );
                    }
                    discoveredAssets.add(Map.of(
                            "schemaName", type.toLowerCase(),
                            "assetName", normalizedAsset,
                            "assetType", "FILE".equals(type) ? "FILE" : "ENDPOINT",
                            "classification", hasPii ? "CONFIDENTIAL" : "INTERNAL",
                            "columns", cols,
                            "relations", List.of()
                    ));
                }

                String snapshotId = "snap-" + UUID.randomUUID().toString().substring(0, 8);
                String canonical = objectMapper.writeValueAsString(discoveredAssets);
                String hash = sha256(canonical);

                // Compare with previous snapshot
                String diffSummary = "Snapshot inicial del esquema";
                try (PreparedStatement prev = ctrl.prepareStatement(
                        "SELECT snapshot_hash, asset_count FROM nx_schema_snapshot WHERE source_id = ? ORDER BY created_at DESC LIMIT 1")) {
                    prev.setString(1, sourceId);
                    try (ResultSet prs = prev.executeQuery()) {
                        if (prs.next()) {
                            String prevHash = prs.getString("snapshot_hash");
                            int prevCount = prs.getInt("asset_count");
                            if (prevHash.equals(hash)) {
                                diffSummary = "Sin cambios estructurales respecto al snapshot anterior";
                            } else {
                                diffSummary = "Cambio de esquema detectado: " + prevCount + " -> " + discoveredAssets.size() + " activos";
                            }
                        }
                    }
                }

                try (PreparedStatement ins = ctrl.prepareStatement(
                        "INSERT INTO nx_schema_snapshot (id, source_id, org_id, snapshot_hash, asset_count, pii_count, diff_summary, created_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
                    ins.setString(1, snapshotId);
                    ins.setString(2, sourceId);
                    ins.setString(3, orgId);
                    ins.setString(4, hash);
                    ins.setInt(5, discoveredAssets.size());
                    ins.setInt(6, totalPii);
                    ins.setString(7, diffSummary);
                    ins.setString(8, actor);
                    ins.executeUpdate();
                }

                for (Map<String, Object> asset : discoveredAssets) {
                    String aid = "ast-" + UUID.randomUUID().toString().substring(0, 8);
                    try (PreparedStatement ains = ctrl.prepareStatement(
                            "INSERT INTO nx_asset (id, snapshot_id, source_id, org_id, schema_name, asset_name, asset_type, classification, columns_json, relations_json) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                        ains.setString(1, aid);
                        ains.setString(2, snapshotId);
                        ains.setString(3, sourceId);
                        ains.setString(4, orgId);
                        ains.setString(5, String.valueOf(asset.get("schemaName")));
                        ains.setString(6, String.valueOf(asset.get("assetName")));
                        ains.setString(7, String.valueOf(asset.get("assetType")));
                        ains.setString(8, String.valueOf(asset.get("classification")));
                        ains.setString(9, objectMapper.writeValueAsString(asset.get("columns")));
                        ains.setString(10, objectMapper.writeValueAsString(asset.get("relations")));
                        ains.executeUpdate();
                    }
                }

                auditService.record(orgId, actor, "DISCOVERY_EXECUTED", "SNAPSHOT", snapshotId,
                        diffSummary, null,
                        "{\"sourceId\":\"" + sourceId + "\",\"assets\":" + discoveredAssets.size() + ",\"piiColumns\":" + totalPii + "}",
                        null);

                return Response.ok(Map.of(
                        "snapshotId", snapshotId,
                        "sourceId", sourceId,
                        "hash", hash,
                        "assetCount", discoveredAssets.size(),
                        "piiCount", totalPii,
                        "diffSummary", diffSummary,
                        "assets", discoveredAssets
                )).build();
            }
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", "Error en descubrimiento: " + e.getMessage())).build();
        }
    }

    @GET
    @Path("/assets")
    public Response listAssets(@QueryParam("sourceId") String sourceId) {
        List<Map<String, Object>> out = new ArrayList<>();
        String sql = sourceId != null && !sourceId.isBlank()
                ? """
                  SELECT a.*, s.name AS source_name, s.connector_type
                  FROM nx_asset a
                  JOIN nx_source s ON s.id = a.source_id
                  WHERE a.snapshot_id = (SELECT id FROM nx_schema_snapshot WHERE source_id = ? ORDER BY created_at DESC LIMIT 1)
                  ORDER BY a.asset_name
                  """
                : """
                  SELECT a.*, s.name AS source_name, s.connector_type
                  FROM nx_asset a
                  JOIN nx_source s ON s.id = a.source_id
                  WHERE a.snapshot_id IN (
                      SELECT DISTINCT ON (source_id) id FROM nx_schema_snapshot ORDER BY source_id, created_at DESC
                  )
                  ORDER BY s.name, a.asset_name
                  """;
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            if (sourceId != null && !sourceId.isBlank()) {
                ps.setString(1, sourceId);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getString("id"));
                    m.put("snapshotId", rs.getString("snapshot_id"));
                    m.put("sourceId", rs.getString("source_id"));
                    m.put("sourceName", rs.getString("source_name"));
                    m.put("connectorType", rs.getString("connector_type"));
                    m.put("schemaName", rs.getString("schema_name"));
                    m.put("assetName", rs.getString("asset_name"));
                    m.put("assetType", rs.getString("asset_type"));
                    m.put("classification", rs.getString("classification"));
                    m.put("columns", objectMapper.readValue(rs.getString("columns_json"), List.class));
                    m.put("relations", rs.getString("relations_json") != null
                            ? objectMapper.readValue(rs.getString("relations_json"), List.class) : List.of());
                    out.add(m);
                }
            }
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
        return Response.ok(Map.of("items", out, "total", out.size())).build();
    }

    private void collectRestObjectColumns(JsonNode obj, Map<String, Map<String, Object>> mergedCols) {
        for (Map.Entry<String, JsonNode> entry : obj.properties()) {
            String colName = entry.getKey();
            boolean isPii = PII_PATTERN.matcher(colName).find() || containsNestedPii(entry.getValue(), 0);
            Map<String, Object> existing = mergedCols.get(colName);
            boolean prevPii = existing != null && Boolean.TRUE.equals(existing.get("pii"));
            boolean finalPii = isPii || prevPii;
            if (existing == null || (finalPii && !prevPii)) {
                mergedCols.put(colName, Map.of(
                        "name", colName,
                        "type", entry.getValue().getNodeType().name(),
                        "nullable", true,
                        "pii", finalPii,
                        "classification", finalPii ? "CONFIDENTIAL" : "INTERNAL"
                ));
            }
        }
    }

    private boolean containsNestedPii(JsonNode node, int depth) {
        if (node == null || depth > 5) return false;
        if (node.isObject()) {
            for (Map.Entry<String, JsonNode> entry : node.properties()) {
                if (PII_PATTERN.matcher(entry.getKey()).find() || containsNestedPii(entry.getValue(), depth + 1)) {
                    return true;
                }
            }
        } else if (node.isArray()) {
            int limit = Math.min(node.size(), 5);
            for (int i = 0; i < limit; i++) {
                if (containsNestedPii(node.get(i), depth + 1)) return true;
            }
        }
        return false;
    }

    private String escapeLike(String value, String escapeChar) {
        if (value == null || escapeChar == null || escapeChar.isEmpty()) return value;
        return value
                .replace(escapeChar, escapeChar + escapeChar)
                .replace("_", escapeChar + "_")
                .replace("%", escapeChar + "%");
    }

    private String sha256(String input) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] hash = md.digest(input.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : hash) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
