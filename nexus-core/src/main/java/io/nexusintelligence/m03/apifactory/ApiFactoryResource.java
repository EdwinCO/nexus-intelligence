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
            if (!Set.of("GET", "POST").contains(method)) {
                return Response.status(Response.Status.BAD_REQUEST)
                        .entity(Map.of("error", "Metodo HTTP no soportado en API Factory (use GET o POST)")).build();
            }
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

            String sourceConnType = null;
            boolean sourceUsesControlDb = false;
            try (Connection cCheck = dataSource.getConnection();
                 PreparedStatement psCheck = cCheck.prepareStatement("SELECT connector_type, config_json FROM nx_source WHERE id = ?")) {
                psCheck.setString(1, sourceId);
                try (ResultSet rsCheck = psCheck.executeQuery()) {
                    if (rsCheck.next()) {
                        sourceConnType = rsCheck.getString(1);
                        String cfgStr = rsCheck.getString(2);
                        if (cfgStr != null && !cfgStr.isBlank()) {
                            sourceUsesControlDb = objectMapper.readTree(cfgStr).path("useControlDb").asBoolean(false);
                        }
                    }
                }
            }
            if (sourceConnType == null) {
                return Response.status(Response.Status.NOT_FOUND)
                        .entity(Map.of("error", "Fuente de datos no encontrada: " + sourceId)).build();
            }
            if ("POST".equals(method) && sourceUsesControlDb) {
                return Response.status(Response.Status.FORBIDDEN)
                        .entity(Map.of("error", "No se permiten servicios POST de escritura sobre la base de datos interna de control de NEXUS")).build();
            }
            boolean isJdbcSource = Set.of("POSTGRESQL", "ORACLE", "SQLSERVER", "MYSQL", "MARIADB").contains(sourceConnType);

            if ("GET".equals(method)) {
                String queryMode = String.valueOf(descriptor.getOrDefault("queryMode", "TABLE")).toUpperCase();
                if ("SQL_QUERY".equals(queryMode)) {
                    if (!isJdbcSource) {
                        return Response.status(Response.Status.BAD_REQUEST)
                                .entity(Map.of("error", "El modo SQL_QUERY solo aplica para fuentes JDBC")).build();
                    }
                    String querySql = descriptor.get("querySql") != null ? String.valueOf(descriptor.get("querySql")) : "";
                    try {
                        List<String> extractedParams = GatewaySqlCompiler.validateReadOnlySql(querySql, sourceConnType);
                        descriptor.put("queryMode", "SQL_QUERY");
                        descriptor.put("queryParams", extractedParams);
                    } catch (IllegalArgumentException ex) {
                        return Response.status(Response.Status.BAD_REQUEST)
                                .entity(Map.of("error", ex.getMessage())).build();
                    }
                } else {
                    // Enforce explicit projection; validate SQL identifiers for JDBC sources and non-empty JSON keys for REST
                    Object projObj = descriptor.get("projection");
                    if (!(projObj instanceof List<?> projList) || projList.isEmpty()) {
                        return Response.status(Response.Status.BAD_REQUEST)
                                .entity(Map.of("error", "Debe seleccionar al menos una columna explicita en la proyeccion")).build();
                    }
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
                }
            } else {
                // POST idempotent delivery API (RT-05 / RT-06 / RT-12)
                Map<String, Object> deliveryCfg = descriptor.get("deliveryConfig") instanceof Map<?, ?> dm
                        ? objectMapper.convertValue(dm, LinkedHashMap.class) : new LinkedHashMap<>();
                String delMode = String.valueOf(deliveryCfg.getOrDefault("mode", "UNCONFIGURED")).toUpperCase();
                if (!Set.of("UNCONFIGURED", "JDBC_INSERT", "JDBC_PROCEDURE", "REST_POST").contains(delMode)) {
                    return Response.status(Response.Status.BAD_REQUEST)
                            .entity(Map.of("error", "Modo de entrega no soportado: " + delMode)).build();
                }
                if ("JDBC_INSERT".equals(delMode)) {
                    String schemaName = String.valueOf(deliveryCfg.getOrDefault("schemaName", "")).trim();
                    String tableName = String.valueOf(deliveryCfg.getOrDefault("tableName", "")).trim();
                    if (!SAFE_IDENT.matcher(tableName).matches() || (!schemaName.isEmpty() && !SAFE_IDENT.matcher(schemaName).matches())) {
                        return Response.status(Response.Status.BAD_REQUEST)
                                .entity(Map.of("error", "Identificador de tabla/esquema invalido para JDBC_INSERT")).build();
                    }
                    Object fmObj = deliveryCfg.get("fieldMap");
                    if (!(fmObj instanceof Map<?, ?> fm) || fm.isEmpty()) {
                        return Response.status(Response.Status.BAD_REQUEST)
                                .entity(Map.of("error", "JDBC_INSERT requiere fieldMap con columnas destino validas")).build();
                    }
                    for (Object colKey : fm.keySet()) {
                        if (!SAFE_IDENT.matcher(String.valueOf(colKey)).matches()) {
                            return Response.status(Response.Status.BAD_REQUEST)
                                    .entity(Map.of("error", "Columna destino SQL invalida en fieldMap: " + colKey)).build();
                        }
                    }
                } else if ("JDBC_PROCEDURE".equals(delMode)) {
                    String schemaName = String.valueOf(deliveryCfg.getOrDefault("schemaName", "")).trim();
                    String procName = String.valueOf(deliveryCfg.getOrDefault("procedureName", "")).trim();
                    if (!SAFE_IDENT.matcher(procName).matches() || (!schemaName.isEmpty() && !SAFE_IDENT.matcher(schemaName).matches())) {
                        return Response.status(Response.Status.BAD_REQUEST)
                                .entity(Map.of("error", "Identificador de procedimiento invalido para JDBC_PROCEDURE")).build();
                    }
                }
                deliveryCfg.put("mode", delMode);
                descriptor.put("deliveryConfig", deliveryCfg);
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
                                   @HeaderParam("X-Nexus-Origin") String originHeader,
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
            GatewayCaller caller = resolveGatewayCaller(ctrl, apiKeyHeader, authHeader);
            if (caller == null) {
                return Response.status(Response.Status.UNAUTHORIZED)
                        .header("X-Correlation-Id", correlationId)
                        .entity(Map.of("error", "Se requiere clave X-Nexus-Api-Key activa o token Bearer valido", "correlationId", correlationId)).build();
            }

            // Prefer latest PUBLISHED GET definition so a newer PENDING_APPROVAL version does not block active routes
            try (PreparedStatement ps = ctrl.prepareStatement(
                    "SELECT a.*, s.connector_type, s.config_json FROM nx_service_api a JOIN nx_source s ON s.id = a.source_id WHERE a.route_path = ? AND a.http_method = 'GET' ORDER BY CASE WHEN a.status = 'PUBLISHED' THEN 0 ELSE 1 END, a.created_at DESC LIMIT 1")) {
                ps.setString(1, route);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return Response.status(Response.Status.NOT_FOUND)
                                .header("X-Correlation-Id", correlationId)
                                .entity(Map.of("error", "Ruta GET no publicada en NEXUS Gateway", "route", route, "correlationId", correlationId)).build();
                    }
                    String apiId = rs.getString("id");
                    String orgId = rs.getString("org_id");
                    String status = rs.getString("status");
                    if (!"PUBLISHED".equals(status)) {
                        return Response.status(Response.Status.FORBIDDEN)
                                .header("X-Correlation-Id", correlationId)
                                .entity(Map.of("error", "Servicio no publicado (estado actual: " + status + ")", "correlationId", correlationId)).build();
                    }

                    String connType = rs.getString("connector_type");
                    JsonNode srcCfg = objectMapper.readTree(rs.getString("config_json"));
                    JsonNode desc = objectMapper.readTree(rs.getString("descriptor_json"));

                    if (caller.orgId() != null && !caller.orgId().isBlank() && !caller.orgId().equals(orgId)) {
                        return Response.status(Response.Status.FORBIDDEN)
                                .header("X-Correlation-Id", correlationId)
                                .entity(Map.of("error", "El consumidor no pertenece a la organizacion propietaria del servicio", "correlationId", correlationId)).build();
                    }

                    // RT-02: Optional configurable scope validation (e.g., internal PGN requests only)
                    Response scopeRejection = evaluateScopeRule(desc.path("scopeRule"), caller, uriInfo, null, originHeader, correlationId, orgId, apiId);
                    if (scopeRejection != null) {
                        return scopeRejection;
                    }

                    // Validate requireAnyOf query parameters if configured (e.g. ["ius", "iuc"])
                    if (desc.path("requireAnyOf").isArray() && !desc.path("requireAnyOf").isEmpty()) {
                        List<String> reqList = new ArrayList<>();
                        boolean anyPresent = false;
                        for (JsonNode n : desc.path("requireAnyOf")) {
                            String p = n.asText("").trim();
                            if (!p.isEmpty()) {
                                reqList.add(p);
                                String v = uriInfo.getQueryParameters().getFirst(p);
                                if (v != null && !v.isBlank()) anyPresent = true;
                            }
                        }
                        if (!reqList.isEmpty() && !anyPresent) {
                            return Response.status(Response.Status.BAD_REQUEST)
                                    .header("X-Correlation-Id", correlationId)
                                    .entity(Map.of(
                                            "error", "Debe enviar al menos uno de los parametros requeridos: " + String.join(", ", reqList),
                                            "code", "PARAMETRO_IDENTIFICADOR_REQUERIDO",
                                            "requiredAnyOf", reqList,
                                            "correlationId", correlationId
                                    )).build();
                        }
                    }

                    int maxPage = Integer.parseInt(configResource.getValue("gateway.max_page_size", "200"));
                    int safeLimit = Math.max(1, Math.min(limit, maxPage));
                    int safeOffset = Math.max(0, offset);

                    List<Map<String, Object>> rows = new ArrayList<>();
                    String queryMode = desc.path("queryMode").asText("TABLE").toUpperCase();
                    if (Set.of("POSTGRESQL", "ORACLE", "SQLSERVER", "MYSQL", "MARIADB").contains(connType)
                            && "SQL_QUERY".equals(queryMode)) {
                        String querySql = desc.path("querySql").asText("");
                        GatewaySqlCompiler.CompiledQuery compiled;
                        try {
                            compiled = GatewaySqlCompiler.compileReadOnlyQuery(querySql, connType);
                        } catch (IllegalArgumentException ex) {
                            return Response.status(Response.Status.BAD_REQUEST)
                                    .header("X-Correlation-Id", correlationId)
                                    .entity(Map.of("error", ex.getMessage(), "correlationId", correlationId)).build();
                        }

                        Set<String> maskedCols = new HashSet<>();
                        desc.path("maskedColumns").forEach(n -> maskedCols.add(n.asText().toLowerCase()));

                        boolean useCtrl = srcCfg.path("useControlDb").asBoolean(false);
                        Connection target = useCtrl ? ctrl
                                : DriverManager.getConnection(SourceResource.buildJdbcUrl(connType, srcCfg),
                                srcCfg.path("username").asText(""), srcCfg.path("password").asText(""));
                        try (PreparedStatement qps = target.prepareStatement(compiled.sql())) {
                            ParameterMetaData pmd = null;
                            try {
                                pmd = qps.getParameterMetaData();
                            } catch (Exception ignored) {
                            }
                            int idx = 1;
                            for (String pName : compiled.paramOrder()) {
                                String val = uriInfo.getQueryParameters().getFirst(pName);
                                bindQueryParameter(qps, pmd, idx++, val);
                            }
                            if (compiled.offsetFirst()) {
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
                                        String key = item.containsKey(cn) ? cn + "_" + i : cn;
                                        Object val = qrs.getObject(i);
                                        if (maskedCols.contains(cn.toLowerCase()) && val != null) {
                                            item.put(key, maskValue(val.toString()));
                                        } else {
                                            item.put(key, val);
                                        }
                                    }
                                    rows.add(item);
                                }
                            }
                        } finally {
                            if (!useCtrl && target != null) target.close();
                        }
                    } else if (Set.of("POSTGRESQL", "ORACLE", "SQLSERVER", "MYSQL", "MARIADB").contains(connType)) {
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

                    Map<String, Object> respBody = new LinkedHashMap<>();
                    respBody.put("correlationId", correlationId);
                    respBody.put("service", rs.getString("name"));
                    respBody.put("version", rs.getString("version"));
                    respBody.put("found", !rows.isEmpty());
                    respBody.put("code", rows.isEmpty() ? "EXPEDIENTE_NO_ENCONTRADO" : "OK");
                    respBody.put("count", rows.size());
                    respBody.put("limit", safeLimit);
                    respBody.put("offset", safeOffset);
                    respBody.put("latencyMs", elapsed);

                    // PV-11 / RT-10: Canonical output contract mapping & completeness reporting
                    JsonNode contractNode = desc.path("outputContract");
                    if (contractNode.isObject() && !contractNode.isEmpty()) {
                        List<Map<String, Object>> mappedRows = new ArrayList<>();
                        Set<String> allUnavailable = new LinkedHashSet<>();
                        for (Map<String, Object> row : rows) {
                            GatewaySqlCompiler.ContractResult cr = GatewaySqlCompiler.applyOutputContract(row, contractNode);
                            mappedRows.add(cr.mapped());
                            allUnavailable.addAll(cr.unavailableFields());
                        }
                        respBody.put("completitud", rows.isEmpty() ? "NO_ENCONTRADO" : (allUnavailable.isEmpty() ? "COMPLETA" : "PARCIAL"));
                        respBody.put("camposNoDisponibles", new ArrayList<>(allUnavailable));
                        respBody.put("requiresHumanValidation", desc.path("requiresHumanValidation").asBoolean(true));
                        respBody.put("data", mappedRows);
                    } else {
                        respBody.put("data", rows);
                    }

                    // RT-03: Traceability audit for structured queries / SQL_QUERY
                    if ("SQL_QUERY".equals(queryMode) || (contractNode.isObject() && !contractNode.isEmpty())) {
                        auditService.record(orgId, "gateway", "GATEWAY_QUERY", "SERVICE_API", apiId,
                                "Consulta " + route + " -> count=" + rows.size() + " (" + elapsed + "ms)",
                                null, "{\"correlationId\":\"" + correlationId + "\",\"found\":" + (!rows.isEmpty()) + ",\"count\":" + rows.size() + "}", null);
                    }

                    return Response.ok(respBody).header("X-Correlation-Id", correlationId).build();
                }
            }
        } catch (Exception e) {
            auditService.record("org-default", "gateway", "GATEWAY_QUERY_ERROR", "SERVICE_API", route,
                    "Error consulta " + route + ": " + e.getMessage(), null, "{\"correlationId\":\"" + correlationId + "\"}", null);
            return Response.serverError()
                    .header("X-Correlation-Id", correlationId)
                    .entity(Map.of("error", "Error en runtime deterministico: " + e.getMessage(), "correlationId", correlationId)).build();
        }
    }

    /**
     * Gateway de Entrega Idempotente (Flujo 3: SIS-DNIE -> SIM | RT-05, RT-06, RT-11, RT-12).
     * Garantiza no duplicidad por X-Idempotency-Key, confirmacion verificable SHA-256 y separacion funcional.
     */
    @POST
    @Path("/gateway/{route:.*}")
    public Response executeDeliveryGateway(@PathParam("route") String rawRoute,
                                           Map<String, Object> body,
                                           @Context UriInfo uriInfo,
                                           @HeaderParam("X-Correlation-Id") String corrHeader,
                                           @HeaderParam("X-Idempotency-Key") String idempHeader,
                                           @HeaderParam("X-Nexus-Api-Key") String apiKeyHeader,
                                           @HeaderParam("X-Nexus-Origin") String originHeader,
                                           @HeaderParam("X-Nexus-Environment") String envHeader,
                                           @HeaderParam("Authorization") String authHeader) {
        String correlationId = corrHeader != null && !corrHeader.isBlank() ? corrHeader : UUID.randomUUID().toString();
        if (!licensingService.isModuleEnabled("M10")) {
            return Response.status(Response.Status.PAYMENT_REQUIRED)
                    .header("X-Correlation-Id", correlationId)
                    .entity(Map.of("error", "Licencia inactiva para Gateway M10", "correlationId", correlationId)).build();
        }

        String route = normalizeRoute(rawRoute);
        long t0 = System.currentTimeMillis();
        Map<String, Object> payload = body != null ? body : Map.of();
        try (Connection ctrl = dataSource.getConnection()) {
            GatewayCaller caller = resolveGatewayCaller(ctrl, apiKeyHeader, authHeader);
            if (caller == null) {
                return Response.status(Response.Status.UNAUTHORIZED)
                        .header("X-Correlation-Id", correlationId)
                        .entity(Map.of("error", "Se requiere clave X-Nexus-Api-Key activa o token Bearer valido", "correlationId", correlationId)).build();
            }

            String targetEnv = envHeader != null && !envHeader.isBlank() ? envHeader.trim().toUpperCase(Locale.ROOT) : null;
            String lookupSql = targetEnv != null
                    ? "SELECT a.*, s.connector_type, s.config_json FROM nx_service_api a JOIN nx_source s ON s.id = a.source_id WHERE a.route_path = ? AND a.http_method = 'POST' AND a.environment = ? ORDER BY CASE WHEN a.status = 'PUBLISHED' THEN 0 ELSE 1 END, a.created_at DESC LIMIT 1"
                    : "SELECT a.*, s.connector_type, s.config_json FROM nx_service_api a JOIN nx_source s ON s.id = a.source_id WHERE a.route_path = ? AND a.http_method = 'POST' ORDER BY CASE WHEN a.status = 'PUBLISHED' THEN 0 ELSE 1 END, a.created_at DESC LIMIT 1";
            try (PreparedStatement ps = ctrl.prepareStatement(lookupSql)) {
                ps.setString(1, route);
                if (targetEnv != null) ps.setString(2, targetEnv);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return Response.status(Response.Status.NOT_FOUND)
                                .header("X-Correlation-Id", correlationId)
                                .entity(Map.of("error", "Ruta POST de entrega no publicada en NEXUS Gateway", "route", route, "correlationId", correlationId)).build();
                    }
                    String apiId = rs.getString("id");
                    String orgId = rs.getString("org_id");
                    String status = rs.getString("status");
                    if (!"PUBLISHED".equals(status)) {
                        return Response.status(Response.Status.FORBIDDEN)
                                .header("X-Correlation-Id", correlationId)
                                .entity(Map.of("error", "Servicio no publicado (estado actual: " + status + ")", "correlationId", correlationId)).build();
                    }

                    String connType = rs.getString("connector_type");
                    JsonNode srcCfg = objectMapper.readTree(rs.getString("config_json"));
                    JsonNode desc = objectMapper.readTree(rs.getString("descriptor_json"));

                    if (caller.orgId() != null && !caller.orgId().isBlank() && !caller.orgId().equals(orgId)) {
                        return Response.status(Response.Status.FORBIDDEN)
                                .header("X-Correlation-Id", correlationId)
                                .entity(Map.of("error", "El consumidor no pertenece a la organizacion propietaria del servicio", "correlationId", correlationId)).build();
                    }

                    // Per-service write authorization on POST delivery routes
                    Response deliveryAuthRejection = authorizeDeliveryCaller(desc.path("deliveryConfig"), caller, correlationId, orgId, apiId);
                    if (deliveryAuthRejection != null) {
                        return deliveryAuthRejection;
                    }

                    // RT-02: Optional scope rule validation
                    Response scopeRejection = evaluateScopeRule(desc.path("scopeRule"), caller, uriInfo, payload, originHeader, correlationId, orgId, apiId);
                    if (scopeRejection != null) {
                        return scopeRejection;
                    }

                    // RT-05: Require idempotency key to prevent duplicate incorporations
                    String idempKey = idempHeader != null && !idempHeader.isBlank()
                            ? idempHeader.trim()
                            : (payload.get("idempotencyKey") != null ? String.valueOf(payload.get("idempotencyKey")).trim() : "");
                    if (idempKey.isEmpty() || idempKey.length() > 255) {
                        return Response.status(Response.Status.BAD_REQUEST)
                                .header("X-Correlation-Id", correlationId)
                                .entity(Map.of(
                                        "error", "Se requiere encabezado X-Idempotency-Key o campo idempotencyKey (max 255 chars) para control de duplicidad (RT-05)",
                                        "code", "IDEMPOTENCY_KEY_REQUERIDA",
                                        "correlationId", correlationId
                                )).build();
                    }

                    JsonNode delCfg = desc.path("deliveryConfig");
                    String delMode = delCfg.path("mode").asText("UNCONFIGURED").toUpperCase();
                    if ("UNCONFIGURED".equals(delMode)) {
                        auditService.record(orgId, caller.callerId(), "DELIVERY_TARGET_UNCONFIGURED", "SERVICE_API", apiId,
                                "Intento de entrega sin mecanismo destino autorizado (PV-03/PV-04)", null,
                                "{\"correlationId\":\"" + correlationId + "\",\"idempotencyKey\":\"" + idempKey + "\"}", null);
                        return Response.status(501)
                                .header("X-Correlation-Id", correlationId)
                                .entity(Map.of(
                                        "error", "El mecanismo oficial de entrega en el sistema destino aun no ha sido autorizado ni configurado (PV-03/PV-04)",
                                        "status", "TARGET_UNCONFIGURED",
                                        "correlationId", correlationId
                                )).build();
                    }

                    String payloadJson = objectMapper.writeValueAsString(payload);
                    String canonicalPayloadJson = objectMapper.writeValueAsString(canonicalizeJsonValue(payload));
                    String payloadSha256 = sha256Hex(canonicalPayloadJson);
                    String entityRef = firstNonBlank(payload, "ius", "iuc", "expedienteId", "entityReference");
                    String instrRef = firstNonBlank(payload, "instrumentoId", "instrumentReference", "radicado");
                    String eventStage = delCfg.path("eventStage").asText("APOYO_TECNICO_ENTREGADO");

                    // RT-05: Atomically claim idempotency slot before calling external target to prevent concurrent duplicates
                    String receiptId = "rcpt-" + UUID.randomUUID().toString().substring(0, 12);
                    int attempt = 1;
                    String initSha = sha256Hex(receiptId + "|" + apiId + "|" + idempKey + "|IN_PROGRESS");
                    int claimed;
                    try (PreparedStatement claimPs = ctrl.prepareStatement("""
                            INSERT INTO nx_delivery_receipt
                            (id, org_id, api_id, idempotency_key, correlation_id, entity_reference, instrument_reference,
                             status, attempt_count, payload_sha256, receipt_sha256, event_stage, updated_at)
                            VALUES (?, ?, ?, ?, ?, ?, ?, 'IN_PROGRESS', 1, ?, ?, ?, NOW())
                            ON CONFLICT (api_id, idempotency_key) DO NOTHING
                            """)) {
                        claimPs.setString(1, receiptId);
                        claimPs.setString(2, orgId);
                        claimPs.setString(3, apiId);
                        claimPs.setString(4, idempKey);
                        claimPs.setString(5, correlationId);
                        claimPs.setString(6, entityRef);
                        claimPs.setString(7, instrRef);
                        claimPs.setString(8, payloadSha256);
                        claimPs.setString(9, initSha);
                        claimPs.setString(10, eventStage);
                        claimed = claimPs.executeUpdate();
                    }

                    if (claimed == 0) {
                        try (PreparedStatement chk = ctrl.prepareStatement(
                                "SELECT id, status, attempt_count, payload_sha256, receipt_sha256, external_reference, event_stage, confirmed_at FROM nx_delivery_receipt WHERE api_id = ? AND idempotency_key = ?")) {
                            chk.setString(1, apiId);
                            chk.setString(2, idempKey);
                            try (ResultSet crs = chk.executeQuery()) {
                                if (!crs.next()) {
                                    return Response.status(Response.Status.CONFLICT)
                                            .header("X-Correlation-Id", correlationId)
                                            .entity(Map.of("error", "Conflicto de concurrencia en clave de idempotencia; reintente", "code", "DELIVERY_CONFLICT", "retryable", true, "correlationId", correlationId)).build();
                                }
                                String existingId = crs.getString("id");
                                String existingStatus = crs.getString("status");
                                String existingPayloadSha = crs.getString("payload_sha256");
                                int prevAttempts = crs.getInt("attempt_count");
                                if (existingPayloadSha != null && !existingPayloadSha.equals(payloadSha256)) {
                                    auditService.record(orgId, caller.callerId(), "DELIVERY_PAYLOAD_MISMATCH", "SERVICE_API", apiId,
                                            "Clave de idempotencia reutilizada con payload diferente (" + idempKey + ")", null,
                                            "{\"receiptId\":\"" + existingId + "\",\"correlationId\":\"" + correlationId + "\"}", null);
                                    return Response.status(Response.Status.CONFLICT)
                                            .header("X-Correlation-Id", correlationId)
                                            .entity(Map.of(
                                                    "error", "La clave X-Idempotency-Key ya fue usada con un documento o contenido distinto (RT-05)",
                                                    "code", "IDEMPOTENCY_KEY_PAYLOAD_MISMATCH",
                                                    "receiptId", existingId,
                                                    "correlationId", correlationId
                                            )).build();
                                }
                                if ("DELIVERED".equals(existingStatus)) {
                                    auditService.record(orgId, caller.callerId(), "DELIVERY_DUPLICATE_BLOCKED", "SERVICE_API", apiId,
                                            "Entrega duplicada bloqueada por RT-05 (" + idempKey + ")", null,
                                            "{\"receiptId\":\"" + existingId + "\",\"correlationId\":\"" + correlationId + "\"}", null);
                                    Map<String, Object> dupResp = new LinkedHashMap<>();
                                    dupResp.put("correlationId", correlationId);
                                    dupResp.put("duplicate", true);
                                    dupResp.put("status", "DELIVERED");
                                    dupResp.put("receiptId", existingId);
                                    dupResp.put("idempotencyKey", idempKey);
                                    dupResp.put("receiptSha256", crs.getString("receipt_sha256"));
                                    dupResp.put("externalReference", crs.getString("external_reference"));
                                    dupResp.put("eventStage", crs.getString("event_stage"));
                                    Timestamp confTs = crs.getTimestamp("confirmed_at");
                                    dupResp.put("confirmedAt", confTs != null ? confTs.toInstant().toString() : null);
                                    dupResp.put("message", "Entrega ya confirmada previamente; incorporacion duplicada evitada (RT-05)");
                                    return Response.ok(dupResp).header("X-Correlation-Id", correlationId).build();
                                }
                                // Reclaim FAILED or stale (>120s) IN_PROGRESS receipt atomically
                                try (PreparedStatement retryPs = ctrl.prepareStatement(
                                        "UPDATE nx_delivery_receipt SET status = 'IN_PROGRESS', attempt_count = attempt_count + 1, correlation_id = ?, updated_at = NOW() WHERE api_id = ? AND idempotency_key = ? AND payload_sha256 = ? AND (status = 'FAILED' OR (status = 'IN_PROGRESS' AND updated_at < NOW() - INTERVAL '120 seconds'))")) {
                                    retryPs.setString(1, correlationId);
                                    retryPs.setString(2, apiId);
                                    retryPs.setString(3, idempKey);
                                    retryPs.setString(4, payloadSha256);
                                    if (retryPs.executeUpdate() == 0) {
                                        return Response.status(Response.Status.CONFLICT)
                                                .header("X-Correlation-Id", correlationId)
                                                .entity(Map.of(
                                                        "error", "Ya existe una entrega en curso para esta clave X-Idempotency-Key; espere antes de reintentar (RT-05)",
                                                        "code", "DELIVERY_IN_PROGRESS",
                                                        "retryable", true,
                                                        "receiptId", existingId,
                                                        "correlationId", correlationId
                                                )).build();
                                    }
                                }
                                receiptId = existingId;
                                attempt = prevAttempts + 1;
                            }
                        }
                    }

                    String externalRef = null;
                    String targetRespJson = null;

                    try {
                        if ("JDBC_INSERT".equals(delMode)) {
                            externalRef = executeJdbcInsertDelivery(ctrl, connType, srcCfg, delCfg, payload, idempKey, correlationId);
                            targetRespJson = "{\"mode\":\"JDBC_INSERT\",\"externalReference\":\"" + externalRef + "\"}";
                        } else if ("JDBC_PROCEDURE".equals(delMode)) {
                            externalRef = executeJdbcProcedureDelivery(ctrl, connType, srcCfg, delCfg, payload, idempKey, correlationId);
                            targetRespJson = "{\"mode\":\"JDBC_PROCEDURE\",\"externalReference\":\"" + externalRef + "\"}";
                        } else if ("REST_POST".equals(delMode)) {
                            String targetUrl = delCfg.path("targetUrl").asText(srcCfg.path("baseUrl").asText(""));
                            String allowedHosts = configResource.getValue("security.egress.allowed_hosts", "");
                            URI targetUri = EgressGuard.validateOutboundUrl(targetUrl, false, allowedHosts);
                            HttpClient hc = HttpClient.newBuilder()
                                    .version(HttpClient.Version.HTTP_1_1)
                                    .followRedirects(HttpClient.Redirect.NEVER)
                                    .connectTimeout(Duration.ofSeconds(5)).build();
                            HttpRequest hreq = HttpRequest.newBuilder(targetUri)
                                    .timeout(Duration.ofSeconds(15))
                                    .header("Content-Type", "application/json")
                                    .header("X-Correlation-Id", correlationId)
                                    .header("X-Idempotency-Key", idempKey)
                                    .POST(HttpRequest.BodyPublishers.ofString(payloadJson, StandardCharsets.UTF_8))
                                    .build();
                            HttpResponse<String> hresp = hc.send(hreq, HttpResponse.BodyHandlers.ofString());
                            if (hresp.statusCode() < 200 || hresp.statusCode() >= 300) {
                                throw new IllegalStateException("Sistema destino respondio HTTP " + hresp.statusCode() + " (se requiere 2xx)");
                            }
                            externalRef = "HTTP-" + hresp.statusCode();
                            targetRespJson = hresp.body() != null && hresp.body().length() <= 4000 ? hresp.body() : "{\"status\":" + hresp.statusCode() + "}";
                        } else {
                            throw new IllegalStateException("Modo de entrega no soportado: " + delMode);
                        }
                    } catch (Exception targetEx) {
                        String failSha = sha256Hex(receiptId + "|" + apiId + "|" + idempKey + "|FAILED|" + attempt);
                        upsertDeliveryReceipt(ctrl, receiptId, orgId, apiId, idempKey, correlationId, entityRef, instrRef,
                                "FAILED", attempt, payloadSha256, failSha, null, eventStage, targetEx.getMessage(), null, null);
                        auditService.record(orgId, "gateway", "DELIVERY_FAILED", "SERVICE_API", apiId,
                                "Fallo entrega " + route + " (intento " + attempt + "): " + targetEx.getMessage(), null,
                                "{\"receiptId\":\"" + receiptId + "\",\"correlationId\":\"" + correlationId + "\"}", null);
                        return Response.status(Response.Status.BAD_GATEWAY)
                                .header("X-Correlation-Id", correlationId)
                                .entity(Map.of(
                                        "correlationId", correlationId,
                                        "status", "FAILED",
                                        "retryable", true,
                                        "attemptCount", attempt,
                                        "receiptId", receiptId,
                                        "error", "Error al entregar al sistema destino: " + targetEx.getMessage()
                                )).build();
                    }

                    Timestamp confirmedAt = new Timestamp(System.currentTimeMillis());
                    String confirmedIso = confirmedAt.toInstant().toString();
                    String receiptSha256 = sha256Hex(receiptId + "|" + apiId + "|" + idempKey + "|" + payloadSha256 + "|" + confirmedIso);
                    upsertDeliveryReceipt(ctrl, receiptId, orgId, apiId, idempKey, correlationId, entityRef, instrRef,
                            "DELIVERED", attempt, payloadSha256, receiptSha256, externalRef, eventStage, null, targetRespJson, confirmedAt);

                    long elapsed = System.currentTimeMillis() - t0;
                    try (PreparedStatement upd = ctrl.prepareStatement(
                            "UPDATE nx_service_api SET call_count = call_count + 1, avg_latency_ms = CASE WHEN call_count = 0 THEN ? ELSE ((avg_latency_ms * call_count) + ?) / (call_count + 1) END WHERE id = ?")) {
                        upd.setDouble(1, elapsed);
                        upd.setDouble(2, elapsed);
                        upd.setString(3, apiId);
                        upd.executeUpdate();
                    }

                    auditService.record(orgId, "gateway", "DELIVERY_CONFIRMED", "SERVICE_API", apiId,
                            "Entrega confirmada " + route + " (" + idempKey + ")", null,
                            "{\"receiptId\":\"" + receiptId + "\",\"receiptSha256\":\"" + receiptSha256 + "\",\"correlationId\":\"" + correlationId + "\"}", null);

                    Map<String, Object> okResp = new LinkedHashMap<>();
                    okResp.put("correlationId", correlationId);
                    okResp.put("duplicate", false);
                    okResp.put("status", "DELIVERED");
                    okResp.put("receiptId", receiptId);
                    okResp.put("idempotencyKey", idempKey);
                    okResp.put("receiptSha256", receiptSha256);
                    okResp.put("externalReference", externalRef);
                    okResp.put("eventStage", eventStage);
                    okResp.put("attemptCount", attempt);
                    okResp.put("confirmedAt", confirmedIso);
                    okResp.put("latencyMs", elapsed);
                    okResp.put("functionalSeparationNote", "Entrega de apoyo tecnico confirmada; no equivale al cierre del proceso disciplinario (RT-12)");
                    return Response.status(Response.Status.CREATED).header("X-Correlation-Id", correlationId).entity(okResp).build();
                }
            }
        } catch (Exception e) {
            return Response.serverError()
                    .header("X-Correlation-Id", correlationId)
                    .entity(Map.of("error", "Error en gateway de entrega: " + e.getMessage(), "correlationId", correlationId)).build();
        }
    }

    @GET
    @Path("/deliveries")
    public Response listDeliveries() {
        List<Map<String, Object>> out = new ArrayList<>();
        String sql = """
                SELECT r.*, a.name AS api_name, a.route_path
                FROM nx_delivery_receipt r
                JOIN nx_service_api a ON a.id = r.api_id
                ORDER BY r.updated_at DESC
                LIMIT 100
                """;
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", rs.getString("id"));
                m.put("apiId", rs.getString("api_id"));
                m.put("apiName", rs.getString("api_name"));
                m.put("routePath", rs.getString("route_path"));
                m.put("idempotencyKey", rs.getString("idempotency_key"));
                m.put("correlationId", rs.getString("correlation_id"));
                m.put("entityReference", rs.getString("entity_reference"));
                m.put("instrumentReference", rs.getString("instrument_reference"));
                m.put("status", rs.getString("status"));
                m.put("attemptCount", rs.getInt("attempt_count"));
                m.put("receiptSha256", rs.getString("receipt_sha256"));
                m.put("externalReference", rs.getString("external_reference"));
                m.put("eventStage", rs.getString("event_stage"));
                m.put("errorMessage", rs.getString("error_message"));
                Timestamp conf = rs.getTimestamp("confirmed_at");
                m.put("confirmedAt", conf != null ? conf.toInstant().toString() : null);
                m.put("updatedAt", rs.getTimestamp("updated_at").toInstant().toString());
                out.add(m);
            }
        } catch (Exception e) {
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
        return Response.ok(Map.of("items", out, "total", out.size())).build();
    }

    private Response evaluateScopeRule(JsonNode scopeRule,
                                       GatewayCaller caller,
                                       UriInfo uriInfo,
                                       Map<String, Object> body,
                                       String originHeader,
                                       String correlationId,
                                       String orgId,
                                       String apiId) {
        if (!scopeRule.isObject() || scopeRule.isEmpty()) {
            return null;
        }
        String rejectCode = scopeRule.path("rejectCode").asText("SOLICITUD_EXCLUIDA_ALCANCE");
        String rejectMsg = scopeRule.path("rejectMessage").asText("Solicitud excluida del alcance autorizado de esta integracion (RT-02)");

        // Optional authenticated consumer allowlist inside scopeRule (matched strictly by unique consumer ID)
        if (scopeRule.path("allowedConsumers").isArray() && !scopeRule.path("allowedConsumers").isEmpty()) {
            boolean allowedByIdentity = "JWT".equals(caller.type())
                    && ("ADMIN".equalsIgnoreCase(caller.role()) || "ARCHITECT".equalsIgnoreCase(caller.role()));
            if (!allowedByIdentity) {
                for (JsonNode n : scopeRule.path("allowedConsumers")) {
                    String allowedId = n.asText("").trim();
                    if (!allowedId.isEmpty() && allowedId.equals(caller.callerId())) {
                        allowedByIdentity = true;
                        break;
                    }
                }
            }
            if (!allowedByIdentity) {
                auditService.record(orgId, caller.callerId(), "GATEWAY_SCOPE_EXCLUDED", "SERVICE_API", apiId,
                        "Consumidor autenticado fuera de scopeRule.allowedConsumers", null,
                        "{\"code\":\"" + rejectCode + "\",\"correlationId\":\"" + correlationId + "\"}", null);
                return Response.status(Response.Status.FORBIDDEN)
                        .header("X-Correlation-Id", correlationId)
                        .entity(Map.of("excluded", true, "code", rejectCode, "error", rejectMsg, "correlationId", correlationId)).build();
            }
        }

        String paramName = scopeRule.path("param").asText("origen").trim();
        boolean required = scopeRule.path("required").asBoolean(true);
        String actual = originHeader != null && !originHeader.isBlank() ? originHeader.trim() : null;
        if (actual == null && uriInfo != null) {
            String qv = uriInfo.getQueryParameters().getFirst(paramName);
            if (qv != null && !qv.isBlank()) actual = qv.trim();
        }
        if (actual == null && body != null && body.get(paramName) != null) {
            String bv = String.valueOf(body.get(paramName)).trim();
            if (!bv.isEmpty()) actual = bv;
        }
        Set<String> allowed = new HashSet<>();
        scopeRule.path("allowedValues").forEach(n -> allowed.add(n.asText("").trim().toUpperCase()));
        if (actual == null) {
            if (!required) return null;
        } else if (allowed.isEmpty() || allowed.contains(actual.toUpperCase())) {
            return null;
        }
        auditService.record(orgId, caller.callerId(), "GATEWAY_SCOPE_EXCLUDED", "SERVICE_API", apiId,
                rejectMsg + " [valor=" + actual + "]", null,
                "{\"code\":\"" + rejectCode + "\",\"correlationId\":\"" + correlationId + "\"}", null);
        return Response.status(Response.Status.FORBIDDEN)
                .header("X-Correlation-Id", correlationId)
                .entity(Map.of(
                        "excluded", true,
                        "code", rejectCode,
                        "error", rejectMsg,
                        "correlationId", correlationId
                )).build();
    }

    private Response authorizeDeliveryCaller(JsonNode delCfg, GatewayCaller caller,
                                             String correlationId, String orgId, String apiId) {
        if ("JWT".equals(caller.type())) {
            if ("ADMIN".equalsIgnoreCase(caller.role()) || "ARCHITECT".equalsIgnoreCase(caller.role())) {
                return null;
            }
            auditService.record(orgId, caller.callerId(), "DELIVERY_FORBIDDEN", "SERVICE_API", apiId,
                    "Rol JWT sin permiso para entregas POST: " + caller.role(), null,
                    "{\"correlationId\":\"" + correlationId + "\"}", null);
            return Response.status(Response.Status.FORBIDDEN)
                    .header("X-Correlation-Id", correlationId)
                    .entity(Map.of("error", "Se requiere rol ADMIN/ARCHITECT o consumidor autorizado en deliveryConfig.allowedConsumers", "correlationId", correlationId)).build();
        }
        JsonNode allowedNode = delCfg.path("allowedConsumers");
        if (allowedNode.isArray() && !allowedNode.isEmpty()) {
            for (JsonNode n : allowedNode) {
                String a = n.asText("").trim();
                if (!a.isEmpty() && a.equals(caller.callerId())) {
                    return null;
                }
            }
        }
        auditService.record(orgId, caller.callerId(), "DELIVERY_FORBIDDEN", "SERVICE_API", apiId,
                "Consumidor API_KEY no autorizado para entrega POST: " + caller.callerId(), null,
                "{\"correlationId\":\"" + correlationId + "\"}", null);
        return Response.status(Response.Status.FORBIDDEN)
                .header("X-Correlation-Id", correlationId)
                .entity(Map.of(
                        "error", "Consumidor no autorizado para ejecutar entregas en este servicio (configure deliveryConfig.allowedConsumers)",
                        "correlationId", correlationId
                )).build();
    }

    private String executeJdbcInsertDelivery(Connection ctrl, String connType, JsonNode srcCfg, JsonNode delCfg,
                                             Map<String, Object> payload, String idempKey, String correlationId) throws Exception {
        String schema = delCfg.path("schemaName").asText("").trim();
        String table = delCfg.path("tableName").asText("").trim();
        if (!SAFE_IDENT.matcher(table).matches() || (!schema.isEmpty() && !SAFE_IDENT.matcher(schema).matches())) {
            throw new IllegalArgumentException("Identificador de tabla/esquema no permitido");
        }
        JsonNode fm = delCfg.path("fieldMap");
        List<String> cols = new ArrayList<>();
        List<Object> vals = new ArrayList<>();
        for (Map.Entry<String, JsonNode> e : fm.properties()) {
            String col = e.getKey().trim();
            if (!SAFE_IDENT.matcher(col).matches()) {
                throw new IllegalArgumentException("Columna destino invalida: " + col);
            }
            String srcField = e.getValue().asText("").trim();
            cols.add(col);
            if ("$idempotencyKey".equals(srcField)) {
                vals.add(idempKey);
            } else if ("$correlationId".equals(srcField)) {
                vals.add(correlationId);
            } else {
                vals.add(payload.get(srcField));
            }
        }
        String qualified = schema.isEmpty() ? table : schema + "." + table;
        String placeholders = String.join(", ", Collections.nCopies(cols.size(), "?"));
        String sql = "INSERT INTO " + qualified + " (" + String.join(", ", cols) + ") VALUES (" + placeholders + ")";
        if (srcCfg.path("useControlDb").asBoolean(false)) {
            throw new SecurityException("Prohibido ejecutar entregas JDBC_INSERT sobre la base de control de NEXUS");
        }
        try (Connection target = DriverManager.getConnection(SourceResource.buildJdbcUrl(connType, srcCfg),
                srcCfg.path("username").asText(""), srcCfg.path("password").asText(""));
             PreparedStatement ps = target.prepareStatement(sql)) {
            for (int i = 0; i < vals.size(); i++) {
                Object v = vals.get(i);
                if (v == null) ps.setNull(i + 1, Types.VARCHAR);
                else ps.setObject(i + 1, v);
            }
            int inserted = ps.executeUpdate();
            return qualified + ":rows=" + inserted;
        }
    }

    private String executeJdbcProcedureDelivery(Connection ctrl, String connType, JsonNode srcCfg, JsonNode delCfg,
                                                Map<String, Object> payload, String idempKey, String correlationId) throws Exception {
        String schema = delCfg.path("schemaName").asText("").trim();
        String proc = delCfg.path("procedureName").asText("").trim();
        if (!SAFE_IDENT.matcher(proc).matches() || (!schema.isEmpty() && !SAFE_IDENT.matcher(schema).matches())) {
            throw new IllegalArgumentException("Identificador de procedimiento no permitido");
        }
        List<String> paramOrder = new ArrayList<>();
        delCfg.path("paramOrder").forEach(n -> paramOrder.add(n.asText("")));
        String qualified = schema.isEmpty() ? proc : schema + "." + proc;
        String placeholders = String.join(", ", Collections.nCopies(paramOrder.size(), "?"));
        String callSql = "{ call " + qualified + "(" + placeholders + ") }";
        if (srcCfg.path("useControlDb").asBoolean(false)) {
            throw new SecurityException("Prohibido ejecutar entregas JDBC_PROCEDURE sobre la base de control de NEXUS");
        }
        try (Connection target = DriverManager.getConnection(SourceResource.buildJdbcUrl(connType, srcCfg),
                srcCfg.path("username").asText(""), srcCfg.path("password").asText(""));
             CallableStatement cs = target.prepareCall(callSql)) {
            for (int i = 0; i < paramOrder.size(); i++) {
                String pName = paramOrder.get(i).trim();
                Object v;
                if ("$idempotencyKey".equals(pName) || ("idempotencyKey".equals(pName) && !payload.containsKey("idempotencyKey"))) {
                    v = idempKey;
                } else if ("$correlationId".equals(pName) || ("correlationId".equals(pName) && !payload.containsKey("correlationId"))) {
                    v = correlationId;
                } else {
                    v = payload.get(pName);
                }
                if (v == null) cs.setNull(i + 1, Types.VARCHAR);
                else cs.setObject(i + 1, v);
            }
            cs.execute();
            return "PROC:" + qualified;
        }
    }

    private void upsertDeliveryReceipt(Connection ctrl, String receiptId, String orgId, String apiId,
                                       String idempKey, String correlationId, String entityRef, String instrRef,
                                       String status, int attempt, String payloadSha, String receiptSha,
                                       String externalRef, String eventStage, String errorMsg, String respJson,
                                       Timestamp confirmedAt) throws Exception {
        String sql = """
                INSERT INTO nx_delivery_receipt
                (id, org_id, api_id, idempotency_key, correlation_id, entity_reference, instrument_reference,
                 status, attempt_count, payload_sha256, receipt_sha256, external_reference, event_stage,
                 error_message, response_json, confirmed_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW())
                ON CONFLICT (api_id, idempotency_key) DO UPDATE SET
                 correlation_id = EXCLUDED.correlation_id,
                 status = EXCLUDED.status,
                 attempt_count = EXCLUDED.attempt_count,
                 payload_sha256 = EXCLUDED.payload_sha256,
                 receipt_sha256 = EXCLUDED.receipt_sha256,
                 external_reference = EXCLUDED.external_reference,
                 event_stage = EXCLUDED.event_stage,
                 error_message = EXCLUDED.error_message,
                 response_json = EXCLUDED.response_json,
                 confirmed_at = EXCLUDED.confirmed_at,
                 updated_at = NOW()
                """;
        try (PreparedStatement ps = ctrl.prepareStatement(sql)) {
            ps.setString(1, receiptId);
            ps.setString(2, orgId);
            ps.setString(3, apiId);
            ps.setString(4, idempKey);
            ps.setString(5, correlationId);
            ps.setString(6, entityRef);
            ps.setString(7, instrRef);
            ps.setString(8, status);
            ps.setInt(9, attempt);
            ps.setString(10, payloadSha);
            ps.setString(11, receiptSha);
            ps.setString(12, externalRef);
            ps.setString(13, eventStage);
            ps.setString(14, errorMsg);
            ps.setString(15, respJson);
            if (confirmedAt == null) ps.setNull(16, Types.TIMESTAMP); else ps.setTimestamp(16, confirmedAt);
            ps.executeUpdate();
        }
    }

    private void bindQueryParameter(PreparedStatement ps, ParameterMetaData pmd, int idx, String rawVal) throws SQLException {
        int sqlType = Types.VARCHAR;
        if (pmd != null) {
            try {
                int detected = pmd.getParameterType(idx);
                if (detected != Types.OTHER) sqlType = detected;
            } catch (Exception ignored) {
            }
        }
        if (rawVal == null || rawVal.isBlank()) {
            ps.setNull(idx, sqlType);
            return;
        }
        String v = rawVal.trim();
        try {
            switch (sqlType) {
                case Types.INTEGER, Types.SMALLINT, Types.TINYINT -> ps.setInt(idx, Integer.parseInt(v));
                case Types.BIGINT -> ps.setLong(idx, Long.parseLong(v));
                case Types.NUMERIC, Types.DECIMAL -> ps.setBigDecimal(idx, new java.math.BigDecimal(v));
                case Types.DOUBLE, Types.FLOAT, Types.REAL -> ps.setDouble(idx, Double.parseDouble(v));
                case Types.BOOLEAN, Types.BIT -> {
                    String lv = v.toLowerCase(Locale.ROOT);
                    if (Set.of("true", "1", "yes", "t", "si").contains(lv)) ps.setBoolean(idx, true);
                    else if (Set.of("false", "0", "no", "f").contains(lv)) ps.setBoolean(idx, false);
                    else ps.setString(idx, v);
                }
                default -> ps.setString(idx, v);
            }
        } catch (NumberFormatException ex) {
            ps.setString(idx, v);
        }
    }

    private Object canonicalizeJsonValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> e : map.entrySet()) {
                sorted.put(String.valueOf(e.getKey()), canonicalizeJsonValue(e.getValue()));
            }
            return sorted;
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            for (Object item : list) out.add(canonicalizeJsonValue(item));
            return out;
        }
        return value;
    }

    private String sha256Hex(String input) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder(digest.length * 2);
        for (byte b : digest) hex.append(String.format("%02x", b));
        return hex.toString();
    }

    private String firstNonBlank(Map<String, Object> map, String... keys) {
        for (String k : keys) {
            Object v = map.get(k);
            if (v != null && !String.valueOf(v).isBlank()) return String.valueOf(v).trim();
        }
        return null;
    }

    private record GatewayCaller(String type, String callerId, String callerName, String orgId, String role) {
    }

    private GatewayCaller resolveGatewayCaller(Connection ctrl, String apiKeyHeader, String authHeader) {
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            Map<String, String> claims = authService.verifyJwt(authHeader.substring(7).trim());
            if (claims != null) {
                return new GatewayCaller(
                        "JWT",
                        claims.getOrDefault("email", claims.getOrDefault("sub", "jwt")),
                        claims.getOrDefault("email", ""),
                        claims.getOrDefault("orgId", "org-default"),
                        claims.getOrDefault("role", "VIEWER")
                );
            }
        }
        if (apiKeyHeader != null && !apiKeyHeader.isBlank()) {
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256")
                        .digest(apiKeyHeader.trim().getBytes(StandardCharsets.UTF_8));
                StringBuilder hex = new StringBuilder();
                for (byte b : digest) hex.append(String.format("%02x", b));
                try (PreparedStatement ps = ctrl.prepareStatement(
                        "SELECT id, name, org_id FROM nx_consumer_app WHERE api_key_hash = ? AND status = 'ACTIVE' LIMIT 1")) {
                    ps.setString(1, hex.toString());
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            return new GatewayCaller("API_KEY", rs.getString("id"), rs.getString("name"), rs.getString("org_id"), "CONSUMER");
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return null;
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
        List<Map<String, Object>> params = new ArrayList<>();
        Map<String, Object> op = new LinkedHashMap<>();
        op.put("summary", name);
        if ("POST".equalsIgnoreCase(method)) {
            params.add(Map.of("name", "X-Idempotency-Key", "in", "header", "required", true, "schema", Map.of("type", "string")));
            op.put("parameters", params);
            op.put("responses", Map.of(
                    "201", Map.of("description", "Entrega confirmada con recibo verificable (RT-06)"),
                    "200", Map.of("description", "Entrega duplicada evitada por idempotencia (RT-05)")
            ));
        } else {
            params.add(Map.of("name", "limit", "in", "query", "schema", Map.of("type", "integer", "default", 25)));
            params.add(Map.of("name", "offset", "in", "query", "schema", Map.of("type", "integer", "default", 0)));
            Object qpObj = desc.get("queryParams");
            if (qpObj instanceof List<?> qps) {
                for (Object p : qps) {
                    params.add(Map.of("name", String.valueOf(p), "in", "query", "schema", Map.of("type", "string")));
                }
            }
            op.put("parameters", params);
            op.put("responses", Map.of("200", Map.of("description", "Consulta gobernada exitosa")));
        }
        spec.put("paths", Map.of("/api/v1/apis/gateway" + route, Map.of(method.toLowerCase(), op)));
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
