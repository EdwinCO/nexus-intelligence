package io.nexusintelligence.m03.apifactory;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class GatewaySqlCompilerTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void compilesMultiTableOracleJoinWithNamedParams() {
        String sql = """
                SELECT e.NUM_IUS, e.NUM_IUC, d.NOM_DEPENDENCIA, e.ETAPA_PROCESAL
                FROM SIM_EXPEDIENTE e
                JOIN SIM_DEPENDENCIA d ON d.ID_DEP = e.ID_DEP
                WHERE (:ius IS NOT NULL AND e.NUM_IUS = :ius)
                   OR (:iuc IS NOT NULL AND e.NUM_IUC = :iuc)
                """;
        GatewaySqlCompiler.CompiledQuery compiled = GatewaySqlCompiler.compileReadOnlyQuery(sql, "ORACLE");
        assertTrue(compiled.offsetFirst());
        assertEquals(List.of("ius", "ius", "iuc", "iuc"), compiled.paramOrder());
        assertTrue(compiled.sql().startsWith("SELECT * FROM ("));
        assertTrue(compiled.sql().endsWith("OFFSET ? ROWS FETCH NEXT ? ROWS ONLY"));
        assertFalse(compiled.sql().contains(":ius"));
    }

    @Test
    void rejectsDmlAndStackedQueries() {
        assertThrows(IllegalArgumentException.class,
                () -> GatewaySqlCompiler.validateReadOnlySql("DELETE FROM sim_expediente WHERE id = :id"));
        assertThrows(IllegalArgumentException.class,
                () -> GatewaySqlCompiler.validateReadOnlySql("SELECT * FROM t; DROP TABLE t"));
        assertThrows(IllegalArgumentException.class,
                () -> GatewaySqlCompiler.validateReadOnlySql("SELECT * FROM t -- comment"));
        assertThrows(IllegalArgumentException.class,
                () -> GatewaySqlCompiler.validateReadOnlySql("SELECT * INTO other_tbl FROM t"));
        assertThrows(IllegalArgumentException.class,
                () -> GatewaySqlCompiler.compileReadOnlyQuery("WITH cte AS (SELECT 1 AS a) SELECT * FROM cte", "SQLSERVER"));
    }

    @Test
    void preservesPostgresTypeCastsAndStringLiterals() {
        String sql = "SELECT e.id::text AS id_txt, 'DELETE' AS tag FROM nx_audit_log e WHERE e.id = :id";
        GatewaySqlCompiler.CompiledQuery compiled = GatewaySqlCompiler.compileReadOnlyQuery(sql, "POSTGRESQL");
        assertEquals(List.of("id"), compiled.paramOrder());
        assertTrue(compiled.sql().contains("e.id::text"));
        assertFalse(compiled.offsetFirst());
    }

    @Test
    void appliesCanonicalOutputContractAndReportsUnavailableFieldsPv11() throws Exception {
        JsonNode contract = mapper.readTree("""
                {
                  "identificacion": { "ius": "NUM_IUS", "iuc": "NUM_IUC", "tipoProceso": "TIPO_PROCESO" },
                  "informacionProcesal": { "fechaHechos": "FECHA_HECHOS", "fechaVencimientoProceso": "FECHA_VENC_PROC" }
                }
                """);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("num_ius", "E-2026-001234");
        row.put("num_iuc", "D-2026-998877");
        row.put("tipo_proceso", "DISCIPLINARIO");
        row.put("fecha_hechos", "2026-05-10");
        row.put("fecha_venc_proc", null);

        GatewaySqlCompiler.ContractResult res = GatewaySqlCompiler.applyOutputContract(row, contract);
        assertEquals("PARCIAL", res.completeness());
        assertEquals(List.of("informacionProcesal.fechaVencimientoProceso"), res.unavailableFields());
        @SuppressWarnings("unchecked")
        Map<String, Object> ident = (Map<String, Object>) res.mapped().get("identificacion");
        assertEquals("E-2026-001234", ident.get("ius"));
    }
}
