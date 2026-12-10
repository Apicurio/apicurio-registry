package io.apicurio.registry.tls;

import io.quarkus.test.junit.QuarkusTestProfile;

import java.util.Map;

/**
 * HTTPS configured through the Quarkus TLS registry, as the operator does, with the PQC enforcement
 * policy that refuses clients without hybrid post-quantum key exchange.
 */
public class HttpSslPqcStrictTestProfile implements QuarkusTestProfile {

    @Override
    public Map<String, String> getConfigOverrides() {
        return Map.of(
                "quarkus.http.ssl-port", "0",
                "quarkus.http.insecure-requests", "disabled",
                "quarkus.tls.key-store.jks.path", "tls/registry-keystore.jks",
                "quarkus.tls.key-store.jks.password", "registrytest",
                "quarkus.tls.protocols", "TLSv1.3",
                "quarkus.tls.pqc-enforcement-policy", "strict");
    }
}
