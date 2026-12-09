package io.apicurio.registry.agents.mcpimport;

import io.quarkus.test.junit.QuarkusTestProfile;
import io.vertx.core.net.PemKeyCertOptions;
import io.vertx.core.net.SelfSignedCertificate;

import java.util.HashMap;
import java.util.Map;

/**
 * MCP import trusting a self-signed certificate for localhost through a named TLS configuration
 * of the Quarkus TLS registry, which the JVM default truststore does not trust.
 */
public class McpImportTlsTestProfile implements QuarkusTestProfile {

    static final String TLS_NAME = "mcp-import-test";

    private static final String CERTIFICATE_PATH = McpImportTlsTestProfile.class.getName() + ".certificate";
    private static final String KEY_PATH = McpImportTlsTestProfile.class.getName() + ".key";

    /**
     * The certificate the test server presents and the TLS configuration trusts. The profile and the
     * test load this class through different class loaders, so the certificate is created once per JVM
     * and its files are found through system properties, not a static field.
     */
    static String certificatePath() {
        create();
        return System.getProperty(CERTIFICATE_PATH);
    }

    static PemKeyCertOptions keyCertOptions() {
        create();
        return new PemKeyCertOptions()
                .setCertPath(System.getProperty(CERTIFICATE_PATH))
                .setKeyPath(System.getProperty(KEY_PATH));
    }

    private static void create() {
        synchronized (System.getProperties()) {
            if (System.getProperty(CERTIFICATE_PATH) == null) {
                SelfSignedCertificate certificate = SelfSignedCertificate.create("localhost");
                System.setProperty(KEY_PATH, certificate.privateKeyPath());
                System.setProperty(CERTIFICATE_PATH, certificate.certificatePath());
            }
        }
    }

    @Override
    public Map<String, String> getConfigOverrides() {
        Map<String, String> overrides = new HashMap<>(McpImportTestProfile.importOverrides());
        overrides.put("quarkus.tls." + TLS_NAME + ".trust-store.pem.certs", certificatePath());
        overrides.put("apicurio.mcp-import.tls-configuration.name", TLS_NAME);
        return overrides;
    }
}
