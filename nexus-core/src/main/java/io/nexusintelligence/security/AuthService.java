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
    String jwtSecret;

    @ConfigProperty(name = "nexus.auth.init-admin-password")
    Optional<String> initAdminPassword;

    void seedAdmin(@Observes StartupEvent ev) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM nx_user");
             ResultSet rs = ps.executeQuery()) {
            if (rs.next() && rs.getInt(1) == 0) {
                String adminPass = initAdminPassword.filter(s -> !s.isBlank())
                        .orElseGet(this::generateRandomPassword);
                createUser("org-default", "admin@nexus.local", "Administrador NEXUS", "ADMIN", adminPass, "system");
                if (initAdminPassword.isEmpty() || initAdminPassword.get().isBlank()) {
                    System.out.println("====================================================================");
                    System.out.println("NEXUS INTELLIGENCE — Contrasena inicial generada para admin@nexus.local:");
                    System.out.println("  " + adminPass);
                    System.out.println("Cambiela o configure NEXUS_INIT_ADMIN_PASSWORD en el primer despliegue.");
                    System.out.println("====================================================================");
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
            mac.init(new SecretKeySpec(jwtSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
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
            Map<String, String> out = new HashMap<>();
            out.put("sub", claims.path("sub").asText(""));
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
                String token = issueJwt(userId, orgId, email, role);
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
        Base64.Encoder enc = Base64.getUrlEncoder().withoutPadding();
        String header = enc.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        long exp = Instant.now().plusSeconds(43200).getEpochSecond();
        String payloadJson = "{\"sub\":\"" + userId + "\",\"org\":\"" + orgId + "\",\"email\":\"" + email + "\",\"role\":\"" + role + "\",\"exp\":" + exp + "}";
        String payload = enc.encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8));
        String signingInput = header + "." + payload;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(jwtSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = enc.encodeToString(mac.doFinal(signingInput.getBytes(StandardCharsets.UTF_8)));
        return signingInput + "." + sig;
    }
}
