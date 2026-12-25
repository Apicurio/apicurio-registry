package io.apicurio.registry.tls;

import io.quarkus.test.junit.QuarkusTestProfile;

import java.util.Map;

/**
 * HTTPS configured through the default Quarkus TLS configuration (quarkus.tls.*), as the operator does,
 * with apicurio.http.ssl.protocols widening it from its TLSv1.3-only default to TLSv1.2 only.
 */
public class HttpSslTlsRegistryProtocolsTestProfile implements QuarkusTestProfile {

    @Override
    public Map<String, String> getConfigOverrides() {
        return Map.of(
                "quarkus.http.ssl-port", "0",
                "quarkus.http.insecure-requests", "disabled",
                "quarkus.tls.key-store.jks.path", "tls/registry-keystore.jks",
                "quarkus.tls.key-store.jks.password", "registrytest",
                "apicurio.http.ssl.protocols", "TLSv1.2");
    }
}
