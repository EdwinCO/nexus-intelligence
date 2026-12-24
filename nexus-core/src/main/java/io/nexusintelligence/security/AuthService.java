package io.nexusintelligence.security;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import io.nexusintelligence.m12.audit.AuditService;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.*;

@ApplicationScoped
public class AuthService {

    @Inject
    DataSource dataSource;

    @Inject
    AuditService auditService;

    @Inject
    ObjectMapper objectMapper;

    @ConfigProperty(name = "nexus.auth.jwt-secret")
    Optional<String> configuredJwtSecret;

    @ConfigProperty(name = "nexus.auth.init-admin-password")
    Optional<String> initAdminPassword;

    @ConfigProperty(name = "nexus.auth.init-password-file", defaultValue = "/tmp/nexus-init-admin.pass")
    String initPasswordFile;

    private volatile String resolvedJwtSecret;

    private String getJwtSecret() {
        if (resolvedJwtSecret != null) return resolvedJwtSecret;
        if (configuredJwtSecret != null && configuredJwtSecret.isPresent() && !configuredJwtSecret.get().isBlank()) {
            resolvedJwtSecret = configuredJwtSecret.get().trim();
            return resolvedJwtSecret;
        }
        try (Connection c = dataSource.getConnection()) {
            try (PreparedStatement ddl = c.prepareStatement(
                    "CREATE TABLE IF NOT EXISTS nx_internal_secret (secret_key VARCHAR(64) PRIMARY KEY, secret_value TEXT NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT NOW())")) {
                ddl.execute();
            }
            byte[] keyBytes = new byte[32];
            new SecureRandom().nextBytes(keyBytes);
            String candidate = Base64.getUrlEncoder().withoutPadding().encodeToString(keyBytes);
            try (PreparedStatement ins = c.prepareStatement(
                    "INSERT INTO nx_internal_secret (secret_key, secret_value) VALUES ('jwt_signing_secret', ?) ON CONFLICT (secret_key) DO NOTHING")) {
                ins.setString(1, candidate);
                ins.executeUpdate();
            }
            try (PreparedStatement sel = c.prepareStatement(
                    "SELECT secret_value FROM nx_internal_secret WHERE secret_key = 'jwt_signing_secret'")) {
                try (ResultSet rs = sel.executeQuery()) {
                    if (rs.next()) {
                        resolvedJwtSecret = rs.getString(1);
                        return resolvedJwtSecret;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        byte[] fallback = new byte[32];
        new SecureRandom().nextBytes(fallback);
        resolvedJwtSecret = Base64.getUrlEncoder().withoutPadding().encodeToString(fallback);
        return resolvedJwtSecret;
    }

    void seedAdmin(@Observes StartupEvent ev) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM nx_user");
             ResultSet rs = ps.executeQuery()) {
            if (rs.next() && rs.getInt(1) == 0) {
                String adminPass = initAdminPassword.filter(s -> !s.isBlank())
                        .orElseGet(this::generateRandomPassword);
                createUser("org-default", "admin@nexus.local", "Administrador NEXUS", "ADMIN", adminPass, "system");
                if (initAdminPassword.isEmpty() || initAdminPassword.get().isBlank()) {
                    java.nio.file.Path passPath = java.nio.file.Path.of(initPasswordFile);
                    java.nio.file.Files.writeString(passPath, adminPass + "\n", StandardCharsets.UTF_8);
                    try {
                        java.nio.file.Files.setPosixFilePermissions(passPath,
                                java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
                    } catch (UnsupportedOperationException ignored) {
                    }
                    System.out.println("NEXUS INTELLIGENCE: contrasena inicial de admin@nexus.local guardada con permisos 0600 en " + passPath.toAbsolutePath());
                }
            }
        } catch (Exception ignored) {
        }
    }

    private String generateRandomPassword() {
        byte[] bytes = new byte[18];
        new SecureRandom().nextBytes(bytes);
        return "Nx-" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public Map<String, String> verifyJwt(String token) {
        try {
            String[] parts = token.split("\\.");
            if (parts.length != 3) return null;
            String signingInput = parts[0] + "." + parts[1];
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(getJwtSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] expectedSig = mac.doFinal(signingInput.getBytes(StandardCharsets.UTF_8));
            byte[] actualSig = Base64.getUrlDecoder().decode(parts[2]);
            if (!MessageDigest.isEqual(expectedSig, actualSig)) {
                return null;
            }
            String payloadJson = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            JsonNode claims = objectMapper.readTree(payloadJson);
            long exp = claims.path("exp").asLong(0);
            if (Instant.now().getEpochSecond() >= exp) {
                return null;
            }
            String sub = claims.path("sub").asText("");
            long iatMs = claims.path("iatMs").asLong(0);
            long revokedBefore = getPasswordChangedAtMs(sub);
            if (revokedBefore > 0 && iatMs < revokedBefore) {
                return null;
            }
            Map<String, String> out = new HashMap<>();
            out.put("sub", sub);
            out.put("org", claims.path("org").asText("org-default"));
            out.put("email", claims.path("email").asText(""));
            out.put("role", claims.path("role").asText(""));
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    public Map<String, Object> createUser(String orgId, String email, String fullName, String role, String rawPassword, String actor) {
        String id = "usr-" + UUID.randomUUID().toString().substring(0, 8);
        String hash = hashPassword(rawPassword);
        String sql = "INSERT INTO nx_user (id, org_id, email, full_name, role, password_hash, active) VALUES (?, ?, ?, ?, ?, ?, TRUE)";
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, id);
            ps.setString(2, orgId != null ? orgId : "org-default");
            ps.setString(3, email.toLowerCase().trim());
            ps.setString(4, fullName);
            ps.setString(5, role.toUpperCase());
            ps.setString(6, hash);
            ps.executeUpdate();
        } catch (Exception e) {
            throw new RuntimeException("Error creando usuario: " + e.getMessage(), e);
        }
        auditService.record(orgId, actor, "USER_CREATED", "USER", id, "Alta de usuario " + role, null, "{\"email\":\"" + email + "\",\"role\":\"" + role + "\"}", null);
        return Map.of("id", id, "email", email, "fullName", fullName, "role", role);
    }

    public Map<String, Object> login(String email, String password) {
        long authStartedAtMs = System.currentTimeMillis();
        String sql = "SELECT id, org_id, email, full_name, role, password_hash, active FROM nx_user WHERE email = ?";
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, email.toLowerCase().trim());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || !rs.getBoolean("active")) {
                    return null;
                }
                if (!verifyPassword(password, rs.getString("password_hash"))) {
                    return null;
                }
                String userId = rs.getString("id");
                String orgId = rs.getString("org_id");
                String fullName = rs.getString("full_name");
                String role = rs.getString("role");
                String token = issueJwt(userId, orgId, email, role, authStartedAtMs);
                auditService.record(orgId, email, "USER_LOGIN", "USER", userId, "Inicio de sesion exitoso", null, null, null);
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("token", token);
                out.put("user", Map.of("id", userId, "orgId", orgId, "email", email, "fullName", fullName, "role", role));
                return out;
            }
        } catch (Exception e) {
            throw new RuntimeException("Error en autenticacion: " + e.getMessage(), e);
        }
    }

    public String changePassword(String email, String currentPassword, String newPassword) {
        String normEmail = email.toLowerCase().trim();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT id, org_id, role, password_hash, active FROM nx_user WHERE email = ?")) {
            ps.setString(1, normEmail);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || !rs.getBoolean("active")) return null;
                if (!verifyPassword(currentPassword, rs.getString("password_hash"))) return null;
                String userId = rs.getString("id");
                String orgId = rs.getString("org_id");
                String role = rs.getString("role");
                String newHash = hashPassword(newPassword);
                try (PreparedStatement upd = c.prepareStatement("UPDATE nx_user SET password_hash = ? WHERE id = ?")) {
                    upd.setString(1, newHash);
                    upd.setString(2, userId);
                    upd.executeUpdate();
                }
                long changedAtMs = System.currentTimeMillis();
                recordPasswordChangedAtMs(c, userId, changedAtMs);
                if ("admin@nexus.local".equals(normEmail)) {
                    try {
                        java.nio.file.Files.deleteIfExists(java.nio.file.Path.of(initPasswordFile));
                    } catch (Exception ignored) {
                    }
                }
                auditService.record(orgId, normEmail, "PASSWORD_CHANGED", "USER", userId,
                        "Cambio de contrasena desde consola web (sesiones previas revocadas)", null, null, null);
                return issueJwt(userId, orgId, normEmail, role, changedAtMs + 1);
            }
        } catch (Exception e) {
            throw new RuntimeException("Error cambiando contrasena: " + e.getMessage(), e);
        }
    }

    private void recordPasswordChangedAtMs(Connection c, String userId, long changedAtMs) {
        try {
            try (PreparedStatement ddl = c.prepareStatement(
                    "CREATE TABLE IF NOT EXISTS nx_internal_secret (secret_key VARCHAR(64) PRIMARY KEY, secret_value TEXT NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT NOW())")) {
                ddl.execute();
            }
            String key = "pwd_rev:" + userId;
            try (PreparedStatement up = c.prepareStatement(
                    "INSERT INTO nx_internal_secret (secret_key, secret_value) VALUES (?, ?) ON CONFLICT (secret_key) DO UPDATE SET secret_value = EXCLUDED.secret_value")) {
                up.setString(1, key);
                up.setString(2, String.valueOf(changedAtMs));
                up.executeUpdate();
            }
        } catch (Exception ignored) {
        }
    }

    private long getPasswordChangedAtMs(String userId) {
        if (userId == null || userId.isBlank() || dataSource == null) return 0;
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT secret_value FROM nx_internal_secret WHERE secret_key = ?")) {
            ps.setString(1, "pwd_rev:" + userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) return Long.parseLong(rs.getString(1));
            }
        } catch (Exception ignored) {
        }
        return 0;
    }

    public List<Map<String, Object>> listUsers() {
        List<Map<String, Object>> out = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT id, org_id, email, full_name, role, active, created_at FROM nx_user ORDER BY created_at DESC");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Map<String, Object> u = new LinkedHashMap<>();
                u.put("id", rs.getString("id"));
                u.put("orgId", rs.getString("org_id"));
                u.put("email", rs.getString("email"));
                u.put("fullName", rs.getString("full_name"));
                u.put("role", rs.getString("role"));
                u.put("active", rs.getBoolean("active"));
                u.put("createdAt", rs.getTimestamp("created_at").toInstant().toString());
                out.add(u);
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        return out;
    }

    private String hashPassword(String password) {
        try {
            byte[] salt = new byte[16];
            new SecureRandom().nextBytes(salt);
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, 65536, 256);
            byte[] hash = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return Base64.getEncoder().encodeToString(salt) + ":" + Base64.getEncoder().encodeToString(hash);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private boolean verifyPassword(String password, String stored) {
        try {
            String[] parts = stored.split(":");
            byte[] salt = Base64.getDecoder().decode(parts[0]);
            byte[] expected = Base64.getDecoder().decode(parts[1]);
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, 65536, 256);
            byte[] actual = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return Arrays.equals(expected, actual);
        } catch (Exception e) {
            return false;
        }
    }

    private String issueJwt(String userId, String orgId, String email, String role) throws Exception {
        return issueJwt(userId, orgId, email, role, System.currentTimeMillis());
    }

    private String issueJwt(String userId, String orgId, String email, String role, long iatMs) throws Exception {
        Base64.Encoder enc = Base64.getUrlEncoder().withoutPadding();
        String header = enc.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        long exp = Instant.now().plusSeconds(43200).getEpochSecond();
        String payloadJson = "{\"sub\":\"" + userId + "\",\"org\":\"" + orgId + "\",\"email\":\"" + email + "\",\"role\":\"" + role + "\",\"iatMs\":" + iatMs + ",\"exp\":" + exp + "}";
        String payload = enc.encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8));
        String signingInput = header + "." + payload;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(getJwtSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = enc.encodeToString(mac.doFinal(signingInput.getBytes(StandardCharsets.UTF_8)));
        return signingInput + "." + sig;
    }
}
