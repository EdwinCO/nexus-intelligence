package io.nexusintelligence.m03.apifactory;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import io.nexusintelligence.m00.licensing.LicensingService;
import io.nexusintelligence.m01.connectors.SourceResource;
import io.nexusintelligence.m12.audit.AuditService;
import io.nexusintelligence.m12.audit.SystemConfigResource;
import io.nexusintelligence.security.AuthService;
import io.nexusintelligence.security.EgressGuard;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;

import javax.sql.DataSource;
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

@Path("/api/v1/apis")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class ApiFactoryResource {

    private static final Pattern SAFE_IDENT = Pattern.compile("^[a-zA-Z_][a-zA-Z0-9_]*$");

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

    @Inject
    AuthService authService;

    @GET
    public Response list() {
        List<Map<String, Object>> out = new ArrayList<>();
        String sql = """
                SELECT a.*, s.name AS source_name, s.connector_type
                FROM nx_service_api a
                JOIN nx_source s ON s.id = a.source_id
                ORDER BY a.created_at DESC
                """;
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                out.add(mapApi(rs));
            }
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
        return Response.ok(Map.of("items", out, "total", out.size())).build();
    }

    @POST
    public Response create(Map<String, Object> body,
                           @HeaderParam("X-Nexus-Actor") @DefaultValue("admin@nexus.local") String actor) {
        if (!licensingService.isModuleEnabled("M03")) {
            return Response.status(Response.Status.PAYMENT_REQUIRED)
                    .entity(Map.of("error", "Licencia inactiva o modulo M03 no habilitado")).build();
        }
        try {
            String id = "api-" + UUID.randomUUID().toString().substring(0, 8);
            String orgId = String.valueOf(body.getOrDefault("orgId", "org-default"));
            String env = String.valueOf(body.getOrDefault("environment", "DEV")).toUpperCase();
            String sourceId = String.valueOf(body.get("sourceId"));
            String assetId = body.get("assetId") != null ? String.valueOf(body.get("assetId")) : null;
            String name = String.valueOf(body.getOrDefault("name", "")).trim();
            String route = normalizeRoute(String.valueOf(body.getOrDefault("routePath", "/v1/" + name.toLowerCase().replaceAll("[^a-z0-9]+", "-"))));
            String method = String.valueOf(body.getOrDefault("httpMethod", "GET")).toUpperCase();
            String version = String.valueOf(body.getOrDefault("version", "1.0.0"));
            String owner = String.valueOf(body.getOrDefault("ownerName", actor));
            String purpose = String.valueOf(body.getOrDefault("purpose", "Servicio interoperable generado por API Factory"));
            String classification = String.valueOf(body.getOrDefault("classification", "INTERNAL"));
            int rateLimit = Integer.parseInt(String.valueOf(body.getOrDefault("rateLimitRpm",
                    configResource.getValue("gateway.default_rate_limit_rpm", "120"))));
            int timeoutMs = Integer.parseInt(String.valueOf(body.getOrDefault("timeoutMs",
                    configResource.getValue("gateway.default_timeout_ms", "5000"))));

            Map<String, Object> descriptor = body.get("descriptor") instanceof Map<?, ?> m
                    ? objectMapper.convertValue(m, LinkedHashMap.class) : new LinkedHashMap<>();

            // Enforce explicit projection; validate SQL identifiers for JDBC sources and non-empty JSON keys for REST
            Object projObj = descriptor.get("projection");
            if (!(projObj instanceof List<?> projList) || projList.isEmpty()) {
                return Response.status(Response.Status.BAD_REQUEST)
                        .entity(Map.of("error", "Debe seleccionar al menos una columna explicita en la proyeccion")).build();
            }
            String sourceConnType = "POSTGRESQL";
            try (Connection cCheck = dataSource.getConnection();
                 PreparedStatement psCheck = cCheck.prepareStatement("SELECT connector_type FROM nx_source WHERE id = ?")) {
                psCheck.setString(1, sourceId);
                try (ResultSet rsCheck = psCheck.executeQuery()) {
                    if (rsCheck.next()) sourceConnType = rsCheck.getString(1);
                }
            }
            boolean isJdbcSource = Set.of("POSTGRESQL", "ORACLE", "SQLSERVER", "MYSQL", "MARIADB").contains(sourceConnType);
            for (Object colObj : projList) {
                String col = String.valueOf(colObj);
                if (isJdbcSource && !SAFE_IDENT.matcher(col).matches()) {
                    return Response.status(Response.Status.BAD_REQUEST)
                            .entity(Map.of("error", "Identificador de columna SQL no permitido por AST: " + col)).build();
                } else if (!isJdbcSource && (col.isBlank() || col.length() > 128)) {
                    return Response.status(Response.Status.BAD_REQUEST)
                            .entity(Map.of("error", "Nombre de campo invalido en proyeccion: " + col)).build();
                }
            }

            // Determine initial status based on environment governance rule (configurable in UI!)
            String cfgKey = "governance." + env.toLowerCase() + ".require_approval";
            boolean requireApproval = Boolean.parseBoolean(configResource.getValue(cfgKey, "DEV".equals(env) ? "false" : "true"));
            String status = requireApproval ? "PENDING_APPROVAL" : "PUBLISHED";

            String openApiJson = generateOpenApi(name, version, route, method, purpose, descriptor);
            String descJson = objectMapper.writeValueAsString(descriptor);

            String sql = """
                    INSERT INTO nx_service_api
                    (id, org_id, environment, source_id, asset_id, name, route_path, http_method, version, status,
                     owner_name, purpose, classification, descriptor_json, openapi_json, rate_limit_rpm, timeout_ms,
                     approved_by, approved_at, created_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """;
            try (Connection c = dataSource.getConnection();
                 PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, id);
                ps.setString(2, orgId);
                ps.setString(3, env);
                ps.setString(4, sourceId);
                ps.setString(5, assetId);
                ps.setString(6, name);
                ps.setString(7, route);
                ps.setString(8, method);
                ps.setString(9, version);
                ps.setString(10, status);
                ps.setString(11, owner);
                ps.setString(12, purpose);
                ps.setString(13, classification);
                ps.setString(14, descJson);
                ps.setString(15, openApiJson);
                ps.setInt(16, rateLimit);
                ps.setInt(17, timeoutMs);
                ps.setString(18, requireApproval ? null : actor);
                if (requireApproval) ps.setNull(19, Types.TIMESTAMP); else ps.setTimestamp(19, new Timestamp(System.currentTimeMillis()));
                ps.setString(20, actor);
                ps.executeUpdate();
            }

            auditService.record(orgId, actor, "API_CREATED", "SERVICE_API", id,
                    "Creacion API " + name + " en " + env + " -> " + status, null,
                    "{\"route\":\"" + route + "\",\"status\":\"" + status + "\"}", null);

            return Response.status(Response.Status.CREATED).entity(Map.of(
                    "id", id, "name", name, "routePath", route, "status", status,
                    "gatewayUrl", "/api/v1/apis/gateway" + route,
                    "openapi", objectMapper.readValue(openApiJson, Map.class)
            )).build();
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
    }

    @POST
    @Path("/{id}/transition")
    public Response transition(@PathParam("id") String id, Map<String, String> body,
                               @HeaderParam("X-Nexus-Actor") @DefaultValue("admin@nexus.local") String actor,
                               @HeaderParam("X-Nexus-Role") @DefaultValue("") String role) {
        String targetStatus = body.getOrDefault("status", "PUBLISHED").toUpperCase();
        String reason = body.getOrDefault("reason", "Cambio de estado desde gobierno");
        if (!Set.of("PUBLISHED", "SUSPENDED", "DEPRECATED", "PENDING_APPROVAL").contains(targetStatus)) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("error", "Estado no permitido")).build();
        }
        try (Connection c = dataSource.getConnection()) {
            String apiEnv = "DEV";
            String createdBy = "";
            try (PreparedStatement sel = c.prepareStatement("SELECT environment, created_by FROM nx_service_api WHERE id = ?")) {
                sel.setString(1, id);
                try (ResultSet rs = sel.executeQuery()) {
                    if (!rs.next()) return Response.status(Response.Status.NOT_FOUND).build();
                    apiEnv = rs.getString("environment");
                    createdBy = rs.getString("created_by");
                }
            }
            if ("PUBLISHED".equals(targetStatus) && !"DEV".equalsIgnoreCase(apiEnv)) {
                if (!"ADMIN".equalsIgnoreCase(role) && !"STEWARD".equalsIgnoreCase(role)) {
                    return Response.status(Response.Status.FORBIDDEN)
                            .entity(Map.of("error", "Aprobar servicios en " + apiEnv + " requiere rol ADMIN o STEWARD")).build();
                }
                if (createdBy != null && createdBy.equalsIgnoreCase(actor) && !"ADMIN".equalsIgnoreCase(role)) {
                    return Response.status(Response.Status.FORBIDDEN)
                            .entity(Map.of("error", "Separacion de funciones: no puede aprobar su propia API en " + apiEnv)).build();
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE nx_service_api SET status = ?, approved_by = CASE WHEN ? = 'PUBLISHED' THEN ? ELSE approved_by END, approved_at = CASE WHEN ? = 'PUBLISHED' THEN NOW() ELSE approved_at END WHERE id = ?")) {
                ps.setString(1, targetStatus);
                ps.setString(2, targetStatus);
                ps.setString(3, actor);
                ps.setString(4, targetStatus);
                ps.setString(5, id);
                ps.executeUpdate();
            }

            auditService.record("org-default", actor, "API_TRANSITION", "SERVICE_API", id,
                    reason, null, "{\"status\":\"" + targetStatus + "\"}", null);
            return Response.ok(Map.of("id", id, "status", targetStatus)).build();
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
    }

    /**
     * Motor de Ejecucion Deterministico (M03 Runtime + M10 Gateway Embebido)
     * Ejecuta cualquier API publicada usando AST seguro con identificadores validados y parametros enlazados.
     */
    @GET
    @Path("/gateway/{route:.*}")
    public Response executeGateway(@PathParam("route") String rawRoute,
                                   @Context UriInfo uriInfo,
                                   @QueryParam("limit") @DefaultValue("25") int limit,
                                   @QueryParam("offset") @DefaultValue("0") int offset,
                                   @HeaderParam("X-Correlation-Id") String corrHeader,
                                   @HeaderParam("X-Nexus-Api-Key") String apiKeyHeader,
                                   @HeaderParam("Authorization") String authHeader) {
        String correlationId = corrHeader != null && !corrHeader.isBlank() ? corrHeader : UUID.randomUUID().toString();
        if (!licensingService.isModuleEnabled("M10")) {
            return Response.status(Response.Status.PAYMENT_REQUIRED)
                    .header("X-Correlation-Id", correlationId)
                    .entity(Map.of("error", "Licencia inactiva para Gateway M10", "correlationId", correlationId)).build();
        }

        String route = normalizeRoute(rawRoute);
        long t0 = System.currentTimeMillis();
        try (Connection ctrl = dataSource.getConnection()) {
            // Authenticate consumer: require valid X-Nexus-Api-Key OR valid Bearer JWT session
            if (!isGatewayAuthorized(ctrl, apiKeyHeader, authHeader)) {
                return Response.status(Response.Status.UNAUTHORIZED)
                        .header("X-Correlation-Id", correlationId)
                        .entity(Map.of("error", "Se requiere clave X-Nexus-Api-Key activa o token Bearer valido", "correlationId", correlationId)).build();
            }

            // Prefer latest PUBLISHED definition so a newer PENDING_APPROVAL version does not block active routes
            try (PreparedStatement ps = ctrl.prepareStatement(
                    "SELECT a.*, s.connector_type, s.config_json FROM nx_service_api a JOIN nx_source s ON s.id = a.source_id WHERE a.route_path = ? ORDER BY CASE WHEN a.status = 'PUBLISHED' THEN 0 ELSE 1 END, a.created_at DESC LIMIT 1")) {
                ps.setString(1, route);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return Response.status(Response.Status.NOT_FOUND)
                                .header("X-Correlation-Id", correlationId)
                                .entity(Map.of("error", "Ruta no publicada en NEXUS Gateway", "route", route, "correlationId", correlationId)).build();
                    }
                    String apiId = rs.getString("id");
                    String status = rs.getString("status");
                    if (!"PUBLISHED".equals(status)) {
                        return Response.status(Response.Status.FORBIDDEN)
                                .header("X-Correlation-Id", correlationId)
                                .entity(Map.of("error", "Servicio no publicado (estado actual: " + status + ")", "correlationId", correlationId)).build();
                    }

                    String connType = rs.getString("connector_type");
                    JsonNode srcCfg = objectMapper.readTree(rs.getString("config_json"));
                    JsonNode desc = objectMapper.readTree(rs.getString("descriptor_json"));

                    int maxPage = Integer.parseInt(configResource.getValue("gateway.max_page_size", "200"));
                    int safeLimit = Math.max(1, Math.min(limit, maxPage));
                    int safeOffset = Math.max(0, offset);

                    List<Map<String, Object>> rows = new ArrayList<>();
                    if (Set.of("POSTGRESQL", "ORACLE", "SQLSERVER", "MYSQL", "MARIADB").contains(connType)) {
                        String schema = desc.path("schemaName").asText("public");
                        String table = desc.path("assetName").asText("");
                        if (!SAFE_IDENT.matcher(table).matches() || (!schema.isBlank() && !SAFE_IDENT.matcher(schema).matches())) {
                            return Response.status(Response.Status.BAD_REQUEST)
                                    .entity(Map.of("error", "Identificador de activo rechazado por compilador AST", "correlationId", correlationId)).build();
                        }

                        List<String> allowedCols = new ArrayList<>();
                        desc.path("projection").forEach(n -> {
                            String col = n.asText();
                            if (SAFE_IDENT.matcher(col).matches()) allowedCols.add(col);
                        });
                        if (allowedCols.isEmpty()) {
                            return Response.status(Response.Status.BAD_REQUEST)
                                    .header("X-Correlation-Id", correlationId)
                                    .entity(Map.of("error", "El contrato no tiene columnas autorizadas en la proyeccion", "correlationId", correlationId)).build();
                        }
                        Set<String> maskedCols = new HashSet<>();
                        desc.path("maskedColumns").forEach(n -> maskedCols.add(n.asText().toLowerCase()));

                        String selectCols = String.join(", ", allowedCols);
                        String qualifiedTable = schema.isBlank() ? table : schema + "." + table;

                        // Dialect-aware safe parameterized filter binding
                        String castType = switch (connType) {
                            case "ORACLE", "SQLSERVER" -> "VARCHAR(4000)";
                            case "MYSQL", "MARIADB" -> "CHAR";
                            default -> "TEXT";
                        };
                        StringBuilder where = new StringBuilder();
                        List<String> bindValues = new ArrayList<>();
                        for (String col : allowedCols) {
                            String val = uriInfo.getQueryParameters().getFirst(col);
                            if (val != null && !val.isBlank()) {
                                where.append(where.isEmpty() ? " WHERE " : " AND ")
                                        .append("CAST(").append(col).append(" AS ").append(castType).append(") = ?");
                                bindValues.add(val);
                            }
                        }

                        // Dialect-aware pagination
                        String sql;
                        boolean offsetFirst = false;
                        if ("ORACLE".equals(connType)) {
                            sql = "SELECT " + selectCols + " FROM " + qualifiedTable + where + " OFFSET ? ROWS FETCH NEXT ? ROWS ONLY";
                            offsetFirst = true;
                        } else if ("SQLSERVER".equals(connType)) {
                            sql = "SELECT " + selectCols + " FROM " + qualifiedTable + where + " ORDER BY 1 OFFSET ? ROWS FETCH NEXT ? ROWS ONLY";
                            offsetFirst = true;
                        } else {
                            sql = "SELECT " + selectCols + " FROM " + qualifiedTable + where + " LIMIT ? OFFSET ?";
                        }

                        boolean useCtrl = srcCfg.path("useControlDb").asBoolean(false);
                        Connection target = useCtrl ? ctrl
                                : DriverManager.getConnection(SourceResource.buildJdbcUrl(connType, srcCfg),
                                srcCfg.path("username").asText(""), srcCfg.path("password").asText(""));
                        try (PreparedStatement qps = target.prepareStatement(sql)) {
                            int idx = 1;
                            for (String v : bindValues) qps.setString(idx++, v);
                            if (offsetFirst) {
                                qps.setInt(idx++, safeOffset);
                                qps.setInt(idx, safeLimit);
                            } else {
                                qps.setInt(idx++, safeLimit);
                                qps.setInt(idx, safeOffset);
                            }
                            try (ResultSet qrs = qps.executeQuery()) {
                                ResultSetMetaData md = qrs.getMetaData();
                                int cc = md.getColumnCount();
                                while (qrs.next()) {
                                    Map<String, Object> item = new LinkedHashMap<>();
                                    for (int i = 1; i <= cc; i++) {
                                        String cn = md.getColumnLabel(i);
                                        Object val = qrs.getObject(i);
                                        if (maskedCols.contains(cn.toLowerCase()) && val != null) {
                                            item.put(cn, maskValue(val.toString()));
                                        } else {
                                            item.put(cn, val);
                                        }
                                    }
                                    rows.add(item);
                                }
                            }
                        } finally {
                            if (!useCtrl && target != null) target.close();
                        }
                    } else if ("REST".equals(connType)) {
                        String baseUrl = srcCfg.path("baseUrl").asText("");
                        String allowedHosts = configResource.getValue("security.egress.allowed_hosts", "");
                        URI targetUri = EgressGuard.validateOutboundUrl(baseUrl, false, allowedHosts);
                        HttpClient hc = HttpClient.newBuilder()
                                .version(HttpClient.Version.HTTP_1_1)
                                .followRedirects(HttpClient.Redirect.NEVER)
                                .connectTimeout(Duration.ofSeconds(5)).build();
                        HttpRequest hreq = HttpRequest.newBuilder(targetUri)
                                .timeout(Duration.ofSeconds(10)).GET().build();
                        HttpResponse<String> hresp = hc.send(hreq, HttpResponse.BodyHandlers.ofString());
                        if (hresp.statusCode() >= 400) {
                            return Response.status(Response.Status.BAD_GATEWAY)
                                    .header("X-Correlation-Id", correlationId)
                                    .entity(Map.of("error", "El servicio REST origen respondio HTTP " + hresp.statusCode(), "correlationId", correlationId)).build();
                        }
                        Set<String> allowedRestCols = new LinkedHashSet<>();
                        desc.path("projection").forEach(n -> allowedRestCols.add(n.asText()));
                        Set<String> maskedRestCols = new HashSet<>();
                        desc.path("maskedColumns").forEach(n -> maskedRestCols.add(n.asText().toLowerCase()));

                        JsonNode bodyNode = objectMapper.readTree(hresp.body());
                        if (bodyNode.isArray()) {
                            int matched = 0;
                            for (JsonNode n : bodyNode) {
                                Map<String, Object> projected = projectRestNode(n, allowedRestCols, maskedRestCols);
                                if (projected.isEmpty()) continue;
                                if (matched++ < safeOffset) continue;
                                rows.add(projected);
                                if (rows.size() >= safeLimit) break;
                            }
                        } else if (bodyNode.isObject()) {
                            if (safeOffset == 0) {
                                Map<String, Object> projected = projectRestNode(bodyNode, allowedRestCols, maskedRestCols);
                                if (!projected.isEmpty()) rows.add(projected);
                            }
                        } else if (!bodyNode.isMissingNode() && !bodyNode.isNull()) {
                            if (safeOffset == 0) {
                                Map<String, Object> projected = projectRestNode(bodyNode, allowedRestCols, maskedRestCols);
                                if (!projected.isEmpty()) rows.add(projected);
                            }
                        }
                    } else {
                        return Response.status(501)
                                .header("X-Correlation-Id", correlationId)
                                .entity(Map.of("error", "Ejecucion directa en Gateway no implementada aun para conector " + connType, "correlationId", correlationId)).build();
                    }

                    long elapsed = System.currentTimeMillis() - t0;
                    try (PreparedStatement upd = ctrl.prepareStatement(
                            "UPDATE nx_service_api SET call_count = call_count + 1, avg_latency_ms = CASE WHEN call_count = 0 THEN ? ELSE ((avg_latency_ms * call_count) + ?) / (call_count + 1) END WHERE id = ?")) {
                        upd.setDouble(1, elapsed);
                        upd.setDouble(2, elapsed);
                        upd.setString(3, apiId);
                        upd.executeUpdate();
                    }

                    return Response.ok(Map.of(
                            "correlationId", correlationId,
                            "service", rs.getString("name"),
                            "version", rs.getString("version"),
                            "count", rows.size(),
                            "limit", safeLimit,
                            "offset", safeOffset,
                            "latencyMs", elapsed,
                            "data", rows
                    )).header("X-Correlation-Id", correlationId).build();
                }
            }
        } catch (Exception e) {
            return Response.serverError()
                    .header("X-Correlation-Id", correlationId)
                    .entity(Map.of("error", "Error en runtime deterministico: " + e.getMessage(), "correlationId", correlationId)).build();
        }
    }

    private boolean isGatewayAuthorized(Connection ctrl, String apiKeyHeader, String authHeader) {
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            if (authService.verifyJwt(authHeader.substring(7).trim()) != null) {
                return true;
            }
        }
        if (apiKeyHeader != null && !apiKeyHeader.isBlank()) {
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256")
                        .digest(apiKeyHeader.trim().getBytes(StandardCharsets.UTF_8));
                StringBuilder hex = new StringBuilder();
                for (byte b : digest) hex.append(String.format("%02x", b));
                try (PreparedStatement ps = ctrl.prepareStatement(
                        "SELECT id FROM nx_consumer_app WHERE api_key_hash = ? AND status = 'ACTIVE' LIMIT 1")) {
                    ps.setString(1, hex.toString());
                    try (ResultSet rs = ps.executeQuery()) {
                        return rs.next();
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    private Map<String, Object> projectRestNode(JsonNode node, Set<String> allowedCols, Set<String> maskedCols) {
        if (!node.isObject()) {
            if (!allowedCols.contains("value")) {
                return Map.of();
            }
            String text = node.asText();
            Object val = maskedCols.contains("value") ? maskValue(text) : text;
            return Map.of("value", val);
        }
        Map<String, Object> raw = objectMapper.convertValue(node, LinkedHashMap.class);
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : raw.entrySet()) {
            String k = e.getKey();
            if (!allowedCols.isEmpty() && !allowedCols.contains(k)) continue;
            Object v = e.getValue();
            if (maskedCols.contains(k.toLowerCase()) && v != null) {
                out.put(k, maskValue(String.valueOf(v)));
            } else {
                out.put(k, v);
            }
        }
        return out;
    }

    private String maskValue(String v) {
        if (v.length() <= 4) return "****";
        return v.substring(0, 2) + "****" + v.substring(v.length() - 2);
    }

    private String normalizeRoute(String r) {
        String clean = r.trim();
        if (!clean.startsWith("/")) clean = "/" + clean;
        return clean.replaceAll("/+", "/");
    }

    private String generateOpenApi(String name, String version, String route, String method, String purpose, Map<String, Object> desc) throws Exception {
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("openapi", "3.1.0");
        spec.put("info", Map.of("title", name, "version", version, "description", purpose));
        spec.put("paths", Map.of(
                "/api/v1/apis/gateway" + route,
                Map.of(method.toLowerCase(), Map.of(
                        "summary", name,
                        "parameters", List.of(
                                Map.of("name", "limit", "in", "query", "schema", Map.of("type", "integer", "default", 25)),
                                Map.of("name", "offset", "in", "query", "schema", Map.of("type", "integer", "default", 0))
                        ),
                        "responses", Map.of("200", Map.of("description", "Consulta gobernada exitosa"))
                ))
        ));
        return objectMapper.writeValueAsString(spec);
    }

    private Map<String, Object> mapApi(ResultSet rs) throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getString("id"));
        m.put("orgId", rs.getString("org_id"));
        m.put("environment", rs.getString("environment"));
        m.put("sourceId", rs.getString("source_id"));
        m.put("sourceName", rs.getString("source_name"));
        m.put("connectorType", rs.getString("connector_type"));
        m.put("name", rs.getString("name"));
        m.put("routePath", rs.getString("route_path"));
        m.put("gatewayUrl", "/api/v1/apis/gateway" + rs.getString("route_path"));
        m.put("httpMethod", rs.getString("http_method"));
        m.put("version", rs.getString("version"));
        m.put("status", rs.getString("status"));
        m.put("ownerName", rs.getString("owner_name"));
        m.put("purpose", rs.getString("purpose"));
        m.put("classification", rs.getString("classification"));
        m.put("rateLimitRpm", rs.getInt("rate_limit_rpm"));
        m.put("timeoutMs", rs.getInt("timeout_ms"));
        m.put("callCount", rs.getLong("call_count"));
        m.put("avgLatencyMs", Math.round(rs.getDouble("avg_latency_ms") * 10.0) / 10.0);
        m.put("descriptor", objectMapper.readValue(rs.getString("descriptor_json"), Map.class));
        m.put("openapi", objectMapper.readValue(rs.getString("openapi_json"), Map.class));
        m.put("createdAt", rs.getTimestamp("created_at").toInstant().toString());
        return m;
    }
}
