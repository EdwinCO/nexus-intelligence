package io.nexusintelligence.m03.apifactory;

import tools.jackson.databind.JsonNode;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Compilador deterministico para consultas SQL parametrizadas de solo lectura (JOINs multi-tabla)
 * y transformacion al contrato canonico de salida con reporte de completitud (PV-11).
 */
public final class GatewaySqlCompiler {

    private static final Pattern START_READ_ONLY = Pattern.compile("^(?i)(SELECT|WITH)\\b.*");
    private static final Pattern START_WITH = Pattern.compile("^(?i)WITH\\b.*");
    private static final Pattern FORBIDDEN_SQL = Pattern.compile(
            "(?i)\\b(INSERT|UPDATE|DELETE|DROP|ALTER|TRUNCATE|CREATE|REPLACE|MERGE|GRANT|REVOKE|EXEC|EXECUTE|CALL|BEGIN|DECLARE|INTO|LOCK|COMMIT|ROLLBACK)\\b");
    private static final Pattern NAMED_PARAM = Pattern.compile("(?<!:):([a-zA-Z_][a-zA-Z0-9_]*)");

    private GatewaySqlCompiler() {
    }

    public record CompiledQuery(String sql, List<String> paramOrder, boolean offsetFirst) {
    }

    public record ContractResult(Map<String, Object> mapped, List<String> unavailableFields, String completeness) {
    }

    public static List<String> validateReadOnlySql(String rawSql) {
        return validateReadOnlySql(rawSql, null);
    }

    public static List<String> validateReadOnlySql(String rawSql, String connType) {
        if (rawSql == null || rawSql.isBlank()) {
            throw new IllegalArgumentException("La consulta SQL no puede estar vacia");
        }
        String trimmed = rawSql.trim();
        if (trimmed.length() > 16000) {
            throw new IllegalArgumentException("La consulta SQL supera el limite maximo de 16000 caracteres");
        }
        String stripped = stripStringLiterals(trimmed);
        if (stripped.contains(";") || stripped.contains("--") || stripped.contains("/*") || stripped.contains("*/")) {
            throw new IllegalArgumentException("La consulta SQL no puede contener punto y coma ni comentarios SQL");
        }
        String singleLine = stripped.replace('\n', ' ').replace('\r', ' ');
        if (!START_READ_ONLY.matcher(singleLine).matches()) {
            throw new IllegalArgumentException("Solo se permiten consultas de lectura que inicien con SELECT o WITH");
        }
        if ("SQLSERVER".equalsIgnoreCase(connType) && START_WITH.matcher(singleLine).matches()) {
            throw new IllegalArgumentException("En SQL Server use consultas SELECT directas o vistas; las CTE (WITH) no son compatibles con subconsultas paginadas");
        }
        Matcher bad = FORBIDDEN_SQL.matcher(stripped);
        if (bad.find()) {
            throw new IllegalArgumentException("Palabra clave SQL no permitida en consulta de solo lectura: " + bad.group(1).toUpperCase());
        }
        List<String> params = new ArrayList<>();
        Matcher m = NAMED_PARAM.matcher(stripped);
        while (m.find()) {
            String name = m.group(1);
            if (!params.contains(name)) {
                params.add(name);
            }
        }
        return params;
    }

    public static CompiledQuery compileReadOnlyQuery(String rawSql, String connType) {
        validateReadOnlySql(rawSql, connType);
        String trimmed = rawSql.trim();

        StringBuilder out = new StringBuilder(trimmed.length() + 64);
        List<String> paramOrder = new ArrayList<>();
        boolean inQuote = false;
        int len = trimmed.length();
        for (int i = 0; i < len; i++) {
            char ch = trimmed.charAt(i);
            if (inQuote) {
                out.append(ch);
                if (ch == '\'') {
                    if (i + 1 < len && trimmed.charAt(i + 1) == '\'') {
                        out.append('\'');
                        i++;
                    } else {
                        inQuote = false;
                    }
                }
                continue;
            }
            if (ch == '\'') {
                inQuote = true;
                out.append(ch);
                continue;
            }
            if (ch == ':') {
                // Preserve PostgreSQL type cast "::"
                if (i + 1 < len && trimmed.charAt(i + 1) == ':') {
                    out.append("::");
                    i++;
                    continue;
                }
                if (i + 1 < len && isIdentStart(trimmed.charAt(i + 1))) {
                    int j = i + 2;
                    while (j < len && isIdentPart(trimmed.charAt(j))) {
                        j++;
                    }
                    String pName = trimmed.substring(i + 1, j);
                    paramOrder.add(pName);
                    out.append('?');
                    i = j - 1;
                    continue;
                }
            }
            out.append(ch);
        }

        String innerSql = out.toString();
        if ("ORACLE".equals(connType)) {
            return new CompiledQuery(
                    "SELECT * FROM (" + innerSql + ") nx_q OFFSET ? ROWS FETCH NEXT ? ROWS ONLY",
                    paramOrder, true);
        }
        if ("SQLSERVER".equals(connType)) {
            return new CompiledQuery(
                    "SELECT * FROM (" + innerSql + ") nx_q ORDER BY 1 OFFSET ? ROWS FETCH NEXT ? ROWS ONLY",
                    paramOrder, true);
        }
        return new CompiledQuery(
                "SELECT * FROM (" + innerSql + ") nx_q LIMIT ? OFFSET ?",
                paramOrder, false);
    }

    public static ContractResult applyOutputContract(Map<String, Object> rawRow, JsonNode contractNode) {
        Map<String, Object> caseInsensitive = new HashMap<>();
        for (Map.Entry<String, Object> e : rawRow.entrySet()) {
            if (e.getKey() != null) {
                caseInsensitive.put(e.getKey().toLowerCase(Locale.ROOT), e.getValue());
            }
        }
        List<String> unavailable = new ArrayList<>();
        Map<String, Object> mapped = mapContractObject(contractNode, caseInsensitive, "", unavailable);
        String completeness = unavailable.isEmpty() ? "COMPLETA" : "PARCIAL";
        return new ContractResult(mapped, unavailable, completeness);
    }

    private static Map<String, Object> mapContractObject(JsonNode node,
                                                         Map<String, Object> rowLower,
                                                         String prefix,
                                                         List<String> unavailable) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> entry : node.properties()) {
            String key = entry.getKey();
            JsonNode val = entry.getValue();
            String path = prefix.isEmpty() ? key : prefix + "." + key;
            if (val.isObject()) {
                out.put(key, mapContractObject(val, rowLower, path, unavailable));
            } else if (val.isString()) {
                String sourceCol = val.asText().trim();
                Object resolved = sourceCol.isEmpty() ? null : rowLower.get(sourceCol.toLowerCase(Locale.ROOT));
                if (resolved == null || (resolved instanceof String s && s.isBlank())) {
                    out.put(key, null);
                    unavailable.add(path);
                } else {
                    out.put(key, resolved);
                }
            }
        }
        return out;
    }

    private static String stripStringLiterals(String sql) {
        StringBuilder sb = new StringBuilder(sql.length());
        boolean inQuote = false;
        for (int i = 0; i < sql.length(); i++) {
            char ch = sql.charAt(i);
            if (inQuote) {
                if (ch == '\'') {
                    if (i + 1 < sql.length() && sql.charAt(i + 1) == '\'') {
                        i++;
                    } else {
                        inQuote = false;
                        sb.append("' '");
                    }
                }
            } else if (ch == '\'') {
                inQuote = true;
            } else {
                sb.append(ch);
            }
        }
        if (inQuote) {
            throw new IllegalArgumentException("Cadena literal SQL sin cerrar");
        }
        return sb.toString();
    }

    private static boolean isIdentStart(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
    }

    private static boolean isIdentPart(char c) {
        return isIdentStart(c) || (c >= '0' && c <= '9');
    }
}
