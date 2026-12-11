package io.apicurio.registry.agents.mcpimport;

import io.quarkus.test.junit.QuarkusTestProfile;
import io.vertx.core.net.PemKeyCertOptions;
import io.vertx.core.net.SelfSignedCertificate;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

/**
 * MCP import trusting a self-signed certificate for localhost through a named TLS configuration
 * of the Quarkus TLS registry, which the JVM default truststore does not trust.
 */
public class McpImportTlsTestProfile implements QuarkusTestProfile {

    static final String TLS_NAME = "mcp-import-test";

    /**
     * Certificate and private key paths, created once per JVM; the test server presents the
     * certificate and the TLS configuration trusts it. The profile and the test load this class in
     * different class loaders, so the paths are kept in a system property both of them read.
     */
    private static final String[] CERTIFICATE_PATHS = ((String) System.getProperties().computeIfAbsent(
            McpImportTlsTestProfile.class.getName() + ".certificate", key -> {
                SelfSignedCertificate certificate = SelfSignedCertificate.create("localhost");
                return certificate.certificatePath() + File.pathSeparator + certificate.privateKeyPath();
            })).split(File.pathSeparator);

    static PemKeyCertOptions keyCertOptions() {
        return new PemKeyCertOptions().setCertPath(CERTIFICATE_PATHS[0]).setKeyPath(CERTIFICATE_PATHS[1]);
    }

    @Override
    public Map<String, String> getConfigOverrides() {
        Map<String, String> overrides = new HashMap<>(McpImportTestProfile.importOverrides());
        overrides.put("quarkus.tls." + TLS_NAME + ".trust-store.pem.certs", CERTIFICATE_PATHS[0]);
        overrides.put("apicurio.mcp-import.tls-configuration.name", TLS_NAME);
        return overrides;
    }
}
