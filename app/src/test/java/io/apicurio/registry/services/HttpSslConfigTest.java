package io.apicurio.registry.services;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HttpSslConfigTest {

    @Test
    void detectsHybridGroupsInJvmOrder() {
        String[] groups = { "SecP384r1MLKEM1024", "x25519", "X25519MLKEM768", "secp256r1" };

        assertEquals(List.of("SecP384r1MLKEM1024", "X25519MLKEM768"),
                HttpSslConfig.hybridPqNamedGroups(groups));
    }

    @Test
    void returnsEmptyForClassicalOnlyGroups() {
        String[] groups = { "x25519", "secp256r1", "secp384r1", "ffdhe2048" };

        assertEquals(List.of(), HttpSslConfig.hybridPqNamedGroups(groups));
    }

    @Test
    void returnsEmptyForNullGroups() {
        assertEquals(List.of(), HttpSslConfig.hybridPqNamedGroups(null));
    }

    @Test
    void detectsLegacyHttpsKeyStoreProperty() {
        Map<String, String> config = Map.of(
                "quarkus.http.ssl.certificate.key-store-file", "/certs/registry.p12");

        assertEquals(Optional.of("quarkus.http.ssl.certificate.key-store-file"),
                HttpSslConfig.legacyHttpsCertificateProperty(name -> Optional.ofNullable(config.get(name))));
    }

    @Test
    void detectsLegacyHttpsPemProperty() {
        Map<String, String> config = Map.of(
                "quarkus.http.ssl.certificate.files", "/certs/cert.pem",
                "quarkus.http.ssl.certificate.key-files", "/certs/key.pem");

        assertEquals(Optional.of("quarkus.http.ssl.certificate.files"),
                HttpSslConfig.legacyHttpsCertificateProperty(name -> Optional.ofNullable(config.get(name))));
    }

    @Test
    void tlsRegistryConfigurationIsNotLegacy() {
        Map<String, String> config = Map.of(
                "quarkus.tls.key-store.p12.path", "/certs/registry.p12",
                "quarkus.http.ssl.certificate.key-store-file", " ");

        assertEquals(Optional.empty(),
                HttpSslConfig.legacyHttpsCertificateProperty(name -> Optional.ofNullable(config.get(name))));
    }
}
