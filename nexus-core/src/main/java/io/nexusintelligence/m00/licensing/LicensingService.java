package io.nexusintelligence.m00.licensing;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import io.nexusintelligence.m12.audit.AuditService;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import javax.sql.DataSource;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

@ApplicationScoped
public class LicensingService {

    private static final Base64.Decoder B64_URL = Base64.getUrlDecoder();

    @Inject
    DataSource dataSource;

    @Inject
    ObjectMapper objectMapper;

    @Inject
    AuditService auditService;

    @ConfigProperty(name = "nexus.license.public-key")
    String publicKeyB64;

    @ConfigProperty(name = "nexus.license.file-path")
    Optional<String> licenseFilePath;

    void onStart(@Observes StartupEvent ev) {
        if (licenseFilePath.isPresent() && !licenseFilePath.get().isBlank()) {
            Path p = Path.of(licenseFilePath.get());
            if (Files.exists(p)) {
                try {
                    String content = Files.readString(p, StandardCharsets.UTF_8);
                    Map<String, Object> cur = getCurrentStatus();
                    if (!Boolean.TRUE.equals(cur.get("valid"))) {
                        activateLicense(content, "system-bootstrap");
                    }
                } catch (Exception ignored) {
                }
            }
        }
    }

    public String getHostFingerprint() {
        String envFp = System.getenv("NEXUS_HOST_FINGERPRINT");
        if (envFp != null && !envFp.isBlank()) {
            return envFp.trim();
        }
        // Persist a stable, non-editable installation fingerprint in nx_internal_secret
        if (dataSource != null) {
            try (Connection c = dataSource.getConnection()) {
                try (PreparedStatement ddl = c.prepareStatement(
                        "CREATE TABLE IF NOT EXISTS nx_internal_secret (secret_key VARCHAR(64) PRIMARY KEY, secret_value TEXT NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT NOW())")) {
                    ddl.execute();
                }
                // Migrate any legacy fingerprint from nx_system_config before generating a new one
                String candidate = null;
                try (PreparedStatement leg = c.prepareStatement(
                        "SELECT config_value FROM nx_system_config WHERE config_key = 'license.host_fingerprint'")) {
                    try (ResultSet rs = leg.executeQuery()) {
                        if (rs.next()) {
                            String v = rs.getString(1);
                            if (v != null && !v.isBlank()) candidate = v.trim();
                        }
                    }
                } catch (Exception ignored) {
                }
                if (candidate == null) {
                    candidate = computeMachineFingerprint();
                }
                try (PreparedStatement ins = c.prepareStatement(
                        "INSERT INTO nx_internal_secret (secret_key, secret_value) VALUES ('host_fingerprint', ?) ON CONFLICT (secret_key) DO NOTHING")) {
                    ins.setString(1, candidate);
                    ins.executeUpdate();
                }
                // Always read back the persisted value so concurrent first calls return the exact same fingerprint
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT secret_value FROM nx_internal_secret WHERE secret_key = 'host_fingerprint'")) {
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            String existing = rs.getString(1);
                            if (existing != null && !existing.isBlank()) return existing;
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return computeMachineFingerprint();
    }

    private String computeMachineFingerprint() {
        try {
            String host = InetAddress.getLocalHost().getHostName();
            String raw = host + "|" + System.getProperty("os.name") + "|" + System.getProperty("os.arch") + "|" + UUID.randomUUID();
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] h = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder("NXFP-");
            for (int i = 0; i < 8; i++) sb.append(String.format("%02X", h[i]));
            return sb.toString();
        } catch (Exception e) {
            return "NXFP-UNKNOWN";
        }
    }

    public Map<String, Object> verifyEnvelope(String envelopeJson) {
        Map<String, Object> res = new LinkedHashMap<>();
        try {
            JsonNode env = objectMapper.readTree(envelopeJson);
            String payloadB64 = env.path("payload").asText("");
            String sigB64 = env.path("signature").asText("");
            if (payloadB64.isBlank() || sigB64.isBlank()) {
                res.put("valid", false);
                res.put("state", "INVALID_FORMAT");
                res.put("message", "Formato de licencia .nlic invalido");
                return res;
            }

            byte[] payloadBytes = B64_URL.decode(payloadB64);
            byte[] sigBytes = B64_URL.decode(sigB64);

            PublicKey publicKey = KeyFactory.getInstance("Ed25519")
                    .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(publicKeyB64.trim())));
            Signature sig = Signature.getInstance("Ed25519");
            sig.initVerify(publicKey);
            sig.update(payloadBytes);

            if (!sig.verify(sigBytes)) {
                res.put("valid", false);
                res.put("state", "INVALID_SIGNATURE");
                res.put("message", "Firma criptografica Ed25519 invalida o archivo alterado");
                return res;
            }

            String payloadStr = new String(payloadBytes, StandardCharsets.UTF_8);
            JsonNode payload = objectMapper.readTree(payloadStr);

            String fp = payload.path("hostFingerprint").isNull() ? "" : payload.path("hostFingerprint").asText("");
            if (!fp.isBlank() && !fp.equalsIgnoreCase(getHostFingerprint())) {
                res.put("valid", false);
                res.put("state", "FINGERPRINT_MISMATCH");
                res.put("message", "Esta licencia esta amarrada a otro servidor (" + fp + ")");
                return res;
            }

            Instant now = Instant.now();
            Instant exp = Instant.parse(payload.path("expiresAt").asText());
            int graceDays = payload.path("graceDays").asInt(15);
            Instant graceLimit = exp.plus(graceDays, ChronoUnit.DAYS);

            String state;
            boolean valid;
            String message;
            long daysRemaining = ChronoUnit.DAYS.between(now, exp);

            if (now.isBefore(exp)) {
                state = "ACTIVE";
                valid = true;
                message = "Licencia valida y activa (" + daysRemaining + " dias restantes)";
            } else if (now.isBefore(graceLimit)) {
                long graceLeft = ChronoUnit.DAYS.between(now, graceLimit);
                state = "GRACE_PERIOD";
                valid = true;
                message = "Licencia vencida en periodo de gracia (" + graceLeft + " dias para renovar sin bloqueo)";
            } else {
                state = "EXPIRED";
                valid = false;
                message = "Licencia expirada. Cargue un archivo .nlic renovado para continuar";
            }

            List<String> modules = new ArrayList<>();
            payload.path("modules").forEach(n -> modules.add(n.asText()));

            res.put("valid", valid);
            res.put("state", state);
            res.put("message", message);
            res.put("licenseId", payload.path("licenseId").asText());
            res.put("customerName", payload.path("customerName").asText());
            res.put("customerTaxId", payload.path("customerTaxId").asText(""));
            res.put("tier", payload.path("tier").asText());
            res.put("modules", modules);
            res.put("limits", objectMapper.convertValue(payload.path("limits"), Map.class));
            res.put("issuedAt", payload.path("issuedAt").asText());
            res.put("expiresAt", payload.path("expiresAt").asText());
            res.put("graceDays", graceDays);
            res.put("daysRemaining", daysRemaining);
            res.put("offlineAllowed", payload.path("offlineAllowed").asBoolean(true));
            res.put("hostFingerprint", getHostFingerprint());
            res.put("payloadJson", payloadStr);
            return res;
        } catch (Exception e) {
            res.put("valid", false);
            res.put("state", "VERIFICATION_ERROR");
            res.put("message", "Error validando licencia: " + e.getMessage());
            return res;
        }
    }

    public Map<String, Object> activateLicense(String envelopeJson, String actor) {
        Map<String, Object> check = verifyEnvelope(envelopeJson);
        if (!Boolean.TRUE.equals(check.get("valid"))) {
            return check;
        }
        try (Connection c = dataSource.getConnection()) {
            boolean prevAuto = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                try (PreparedStatement off = c.prepareStatement("UPDATE nx_license SET active = FALSE WHERE active = TRUE")) {
                    off.executeUpdate();
                }
                String sql = """
                        INSERT INTO nx_license (id, license_id, customer_name, customer_tax_id, tier, envelope_json, payload_json, activated_by, active)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, TRUE)
                        """;
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setString(1, "lic-" + UUID.randomUUID().toString().substring(0, 8));
                    ps.setString(2, (String) check.get("licenseId"));
                    ps.setString(3, (String) check.get("customerName"));
                    ps.setString(4, (String) check.get("customerTaxId"));
                    ps.setString(5, (String) check.get("tier"));
                    ps.setString(6, envelopeJson);
                    ps.setString(7, (String) check.get("payloadJson"));
                    ps.setString(8, actor);
                    ps.executeUpdate();
                }
                c.commit();
            } catch (Exception ex) {
                try { c.rollback(); } catch (Exception ignored) {}
                throw ex;
            } finally {
                try { c.setAutoCommit(prevAuto); } catch (Exception ignored) {}
            }
        } catch (Exception e) {
            throw new RuntimeException("Error guardando licencia: " + e.getMessage(), e);
        }

        auditService.record("org-default", actor, "LICENSE_ACTIVATED", "LICENSE",
                (String) check.get("licenseId"),
                "Activacion de licencia Ed25519 tier " + check.get("tier"),
                null, (String) check.get("payloadJson"), null);

        check.remove("payloadJson");
        return check;
    }

    public Map<String, Object> getCurrentStatus() {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT envelope_json, activated_by, activated_at FROM nx_license WHERE active = TRUE ORDER BY activated_at DESC LIMIT 1");
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                Map<String, Object> st = verifyEnvelope(rs.getString("envelope_json"));
                st.remove("payloadJson");
                st.put("activatedBy", rs.getString("activated_by"));
                st.put("activatedAt", rs.getTimestamp("activated_at").toInstant().toString());
                return st;
            }
        } catch (Exception e) {
            return Map.of("valid", false, "state", "DB_ERROR", "message", e.getMessage(), "hostFingerprint", getHostFingerprint());
        }
        return Map.of(
                "valid", false,
                "state", "UNLICENSED",
                "message", "Plataforma sin licencia activa. Cargue su archivo .nlic para activar NEXUS INTELLIGENCE.",
                "hostFingerprint", getHostFingerprint()
        );
    }

    public boolean isModuleEnabled(String moduleCode) {
        Map<String, Object> st = getCurrentStatus();
        if (!Boolean.TRUE.equals(st.get("valid"))) return false;
        Object mods = st.get("modules");
        if (mods instanceof List<?> list) {
            return list.contains(moduleCode);
        }
        return false;
    }
}
