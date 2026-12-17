import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * NEXUS INTELLIGENCE — M00 Licensing CLI (Ed25519)
 * Herramienta privada del fabricante para generar pares de llaves, emitir licencias .nlic
 * firmadas criptograficamente y verificarlas 100% offline.
 *
 * Uso (Java 25 LTS):
 *   java NexusLicenseCli.java keygen --out ./keys
 *   java NexusLicenseCli.java issue --private-key ./keys/nexus-issuer.priv --customer "Entidad Demo" --tier ENTERPRISE --days 365 --out ./entidad.nlic
 *   java NexusLicenseCli.java verify --public-key ./keys/nexus-issuer.pub --license ./entidad.nlic
 *   java NexusLicenseCli.java inspect --license ./entidad.nlic
 */
public class NexusLicenseCli {

    private static final Base64.Encoder B64_URL = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64_URL_DEC = Base64.getUrlDecoder();

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            printUsage();
            System.exit(1);
        }
        String cmd = args[0];
        Map<String, String> opts = parseOpts(args, 1);

        switch (cmd) {
            case "keygen" -> keygen(opts);
            case "issue" -> issue(opts);
            case "verify" -> verify(opts);
            case "inspect" -> inspect(opts);
            default -> {
                System.err.println("Comando desconocido: " + cmd);
                printUsage();
                System.exit(1);
            }
        }
    }

    private static void keygen(Map<String, String> opts) throws Exception {
        Path outDir = Path.of(opts.getOrDefault("out", "./keys"));
        Files.createDirectories(outDir);

        KeyPairGenerator kpg = KeyPairGenerator.getInstance("Ed25519");
        KeyPair kp = kpg.generateKeyPair();

        String privB64 = Base64.getEncoder().encodeToString(kp.getPrivate().getEncoded());
        String pubB64 = Base64.getEncoder().encodeToString(kp.getPublic().getEncoded());

        Path privPath = outDir.resolve("nexus-issuer.priv");
        Path pubPath = outDir.resolve("nexus-issuer.pub");

        Files.writeString(privPath, privB64 + "\n", StandardCharsets.UTF_8);
        try {
            Files.setPosixFilePermissions(privPath, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException ignored) {
            // Non-POSIX filesystem (e.g. Windows); restrict via File API
            privPath.toFile().setReadable(false, false);
            privPath.toFile().setReadable(true, true);
            privPath.toFile().setWritable(false, false);
            privPath.toFile().setWritable(true, true);
        }
        Files.writeString(pubPath, pubB64 + "\n", StandardCharsets.UTF_8);

        System.out.println("Par de llaves Ed25519 generado:");
        System.out.println("  Llave privada (CUSTODIAR FUERA DEL REPO): " + privPath.toAbsolutePath());
        System.out.println("  Llave publica (embeber en nexus-core):    " + pubPath.toAbsolutePath());
        System.out.println("  PUBLIC_KEY_B64=" + pubB64);
    }

    private static void issue(Map<String, String> opts) throws Exception {
        String privFile = requireOpt(opts, "private-key");
        String customer = requireOpt(opts, "customer");
        String taxId = opts.getOrDefault("tax-id", "N/A");
        String tier = opts.getOrDefault("tier", "ENTERPRISE").toUpperCase();
        int days = Integer.parseInt(opts.getOrDefault("days", "365"));
        int graceDays = Integer.parseInt(opts.getOrDefault("grace-days", "15"));
        String domain = opts.getOrDefault("domain", "");
        String fingerprint = opts.getOrDefault("fingerprint", "");
        String outFile = opts.getOrDefault("out", "./license.nlic");

        String modulesJson = switch (tier) {
            case "STARTER" -> "[\"M00\",\"M01\",\"M02\",\"M03\",\"M10\",\"M11\",\"M12\"]";
            case "PRO" -> "[\"M00\",\"M01\",\"M02\",\"M03\",\"M04\",\"M05\",\"M06\",\"M07\",\"M10\",\"M11\",\"M12\"]";
            default -> "[\"M00\",\"M01\",\"M02\",\"M03\",\"M04\",\"M05\",\"M06\",\"M07\",\"M08\",\"M09\",\"M10\",\"M11\",\"M12\"]";
        };

        int maxSources = Integer.parseInt(opts.getOrDefault("max-sources", switch (tier) {
            case "STARTER" -> "5";
            case "PRO" -> "25";
            default -> "500";
        }));
        int maxApis = Integer.parseInt(opts.getOrDefault("max-apis", switch (tier) {
            case "STARTER" -> "25";
            case "PRO" -> "150";
            default -> "2000";
        }));
        int maxFlows = Integer.parseInt(opts.getOrDefault("max-flows", switch (tier) {
            case "STARTER" -> "10";
            case "PRO" -> "50";
            default -> "500";
        }));
        int maxUsers = Integer.parseInt(opts.getOrDefault("max-users", switch (tier) {
            case "STARTER" -> "10";
            case "PRO" -> "50";
            default -> "1000";
        }));
        int maxOrgs = Integer.parseInt(opts.getOrDefault("max-orgs", switch (tier) {
            case "STARTER" -> "1";
            case "PRO" -> "3";
            default -> "100";
        }));

        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        Instant exp = now.plus(days, ChronoUnit.DAYS);
        String licenseId = "NLIC-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();

        String payloadJson = "{"
                + "\"licenseId\":\"" + esc(licenseId) + "\","
                + "\"customerName\":\"" + esc(customer) + "\","
                + "\"customerTaxId\":\"" + esc(taxId) + "\","
                + "\"tier\":\"" + esc(tier) + "\","
                + "\"modules\":" + modulesJson + ","
                + "\"limits\":{"
                + "\"maxSources\":" + maxSources + ","
                + "\"maxApis\":" + maxApis + ","
                + "\"maxFlows\":" + maxFlows + ","
                + "\"maxUsers\":" + maxUsers + ","
                + "\"maxOrganizations\":" + maxOrgs
                + "},"
                + "\"issuedAt\":\"" + now + "\","
                + "\"expiresAt\":\"" + exp + "\","
                + "\"graceDays\":" + graceDays + ","
                + "\"allowedDomain\":" + (domain.isEmpty() ? "null" : "\"" + esc(domain) + "\"") + ","
                + "\"hostFingerprint\":" + (fingerprint.isEmpty() ? "null" : "\"" + esc(fingerprint) + "\"") + ","
                + "\"offlineAllowed\":true"
                + "}";

        String privB64 = Files.readString(Path.of(privFile), StandardCharsets.UTF_8).trim();
        byte[] privBytes = Base64.getDecoder().decode(privB64);
        PrivateKey privateKey = KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(privBytes));

        byte[] payloadBytes = payloadJson.getBytes(StandardCharsets.UTF_8);
        Signature sig = Signature.getInstance("Ed25519");
        sig.initSign(privateKey);
        sig.update(payloadBytes);
        byte[] signatureBytes = sig.sign();

        String envelope = "{\n"
                + "  \"version\": 1,\n"
                + "  \"algorithm\": \"Ed25519\",\n"
                + "  \"payload\": \"" + B64_URL.encodeToString(payloadBytes) + "\",\n"
                + "  \"signature\": \"" + B64_URL.encodeToString(signatureBytes) + "\"\n"
                + "}\n";

        Path outPath = Path.of(outFile);
        if (outPath.getParent() != null) Files.createDirectories(outPath.getParent());
        Files.writeString(outPath, envelope, StandardCharsets.UTF_8);

        System.out.println("Licencia emitida exitosamente:");
        System.out.println("  Archivo:   " + outPath.toAbsolutePath());
        System.out.println("  ID:        " + licenseId);
        System.out.println("  Cliente:   " + customer + " (" + tier + ")");
        System.out.println("  Vigencia:  " + now + " -> " + exp + " (gracia: " + graceDays + " dias)");
    }

    private static void verify(Map<String, String> opts) throws Exception {
        String pubFile = requireOpt(opts, "public-key");
        String licFile = requireOpt(opts, "license");

        String content = Files.readString(Path.of(licFile), StandardCharsets.UTF_8);
        String payloadB64 = extractJsonField(content, "payload");
        String sigB64 = extractJsonField(content, "signature");

        byte[] payloadBytes = B64_URL_DEC.decode(payloadB64);
        byte[] sigBytes = B64_URL_DEC.decode(sigB64);

        String pubB64 = Files.readString(Path.of(pubFile), StandardCharsets.UTF_8).trim();
        PublicKey publicKey = KeyFactory.getInstance("Ed25519")
                .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(pubB64)));

        Signature sig = Signature.getInstance("Ed25519");
        sig.initVerify(publicKey);
        sig.update(payloadBytes);
        boolean ok = sig.verify(sigBytes);

        System.out.println("Firma Ed25519 valida: " + ok);
        System.out.println("Payload: " + new String(payloadBytes, StandardCharsets.UTF_8));
        if (!ok) System.exit(2);
    }

    private static void inspect(Map<String, String> opts) throws Exception {
        String licFile = requireOpt(opts, "license");
        String content = Files.readString(Path.of(licFile), StandardCharsets.UTF_8);
        String payloadB64 = extractJsonField(content, "payload");
        System.out.println(new String(B64_URL_DEC.decode(payloadB64), StandardCharsets.UTF_8));
    }

    private static Map<String, String> parseOpts(String[] args, int start) {
        Map<String, String> map = new HashMap<>();
        for (int i = start; i < args.length; i++) {
            if (args[i].startsWith("--") && i + 1 < args.length) {
                map.put(args[i].substring(2), args[++i]);
            }
        }
        return map;
    }

    private static String requireOpt(Map<String, String> opts, String key) {
        String v = opts.get(key);
        if (v == null || v.isBlank()) {
            System.err.println("Falta parametro obligatorio: --" + key);
            System.exit(1);
        }
        return v;
    }

    private static String extractJsonField(String json, String field) {
        String token = "\"" + field + "\"";
        int idx = json.indexOf(token);
        if (idx < 0) throw new IllegalArgumentException("Campo no encontrado: " + field);
        int colon = json.indexOf(':', idx + token.length());
        int q1 = json.indexOf('"', colon + 1);
        int q2 = json.indexOf('"', q1 + 1);
        return json.substring(q1 + 1, q2);
    }

    private static String esc(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static void printUsage() {
        System.out.println("""
                NEXUS INTELLIGENCE — M00 Licensing CLI (Ed25519)
                Comandos:
                  keygen  --out <dir>
                  issue   --private-key <file> --customer <name> [--tax-id <nit>] [--tier STARTER|PRO|ENTERPRISE|GOBIERNO] [--days 365] [--grace-days 15] [--domain <dom>] [--fingerprint <fp>] --out <file.nlic>
                  verify  --public-key <file> --license <file.nlic>
                  inspect --license <file.nlic>
                """);
    }
}
