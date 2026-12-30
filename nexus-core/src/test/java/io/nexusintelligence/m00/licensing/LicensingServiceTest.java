package io.nexusintelligence.m00.licensing;

import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class LicensingServiceTest {

    @Test
    void verifiesValidAndRejectsTamperedEd25519License() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("Ed25519");
        KeyPair kp = kpg.generateKeyPair();

        LicensingService svc = new LicensingService();
        svc.objectMapper = new ObjectMapper();
        svc.publicKeyB64 = Base64.getEncoder().encodeToString(kp.getPublic().getEncoded());

        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        String payload = "{\"licenseId\":\"NLIC-TEST1\",\"customerName\":\"Entidad Prueba\",\"tier\":\"GOBIERNO\","
                + "\"modules\":[\"M00\",\"M01\",\"M03\"],\"limits\":{\"maxSources\":10},"
                + "\"issuedAt\":\"" + now + "\",\"expiresAt\":\"" + now.plus(30, ChronoUnit.DAYS) + "\","
                + "\"graceDays\":15,\"hostFingerprint\":null,\"offlineAllowed\":true}";

        Signature sig = Signature.getInstance("Ed25519");
        sig.initSign(kp.getPrivate());
        sig.update(payload.getBytes(StandardCharsets.UTF_8));
        byte[] sigBytes = sig.sign();

        Base64.Encoder urlEnc = Base64.getUrlEncoder().withoutPadding();
        String validEnv = "{\"version\":1,\"algorithm\":\"Ed25519\",\"payload\":\""
                + urlEnc.encodeToString(payload.getBytes(StandardCharsets.UTF_8))
                + "\",\"signature\":\"" + urlEnc.encodeToString(sigBytes) + "\"}";

        Map<String, Object> ok = svc.verifyEnvelope(validEnv);
        assertEquals(true, ok.get("valid"));
        assertEquals("ACTIVE", ok.get("state"));
        assertEquals("GOBIERNO", ok.get("tier"));

        // Tamper payload
        String tampered = payload.replace("GOBIERNO", "ENTERPRISE");
        String badEnv = "{\"version\":1,\"algorithm\":\"Ed25519\",\"payload\":\""
                + urlEnc.encodeToString(tampered.getBytes(StandardCharsets.UTF_8))
                + "\",\"signature\":\"" + urlEnc.encodeToString(sigBytes) + "\"}";

        Map<String, Object> fail = svc.verifyEnvelope(badEnv);
        assertEquals(false, fail.get("valid"));
        assertEquals("INVALID_SIGNATURE", fail.get("state"));
    }
}
