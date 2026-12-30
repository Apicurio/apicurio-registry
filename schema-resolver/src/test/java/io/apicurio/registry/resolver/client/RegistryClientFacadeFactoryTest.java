/*
 * Copyright 2025 Red Hat
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.apicurio.registry.resolver.client;

import io.apicurio.registry.client.common.RegistryClientOptions;
import io.apicurio.registry.client.common.RegistryClientOptions.KeyStoreType;
import io.apicurio.registry.client.common.RegistryClientOptions.TrustStoreType;
import io.apicurio.registry.resolver.config.SchemaResolverConfig;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class RegistryClientFacadeFactoryTest {

    @Test
    void testCreateClientWithExplicitUrlVersion2() {
        Map<String, Object> props = new HashMap<>();
        props.put(SchemaResolverConfig.REGISTRY_URL, "http://apicurio:8081");
        props.put(SchemaResolverConfig.REGISTRY_URL_VERSION, "2");

        RegistryClientFacade facade = RegistryClientFacadeFactory.create(new SchemaResolverConfig(props));
        assertInstanceOf(RegistryClientFacadeImpl_v2.class, facade);
    }

    @ParameterizedTest
    @ValueSource(strings = {"V2", "v2", "2.0", " 2 ", "2 "})
    void testCreateClientWithExplicitUrlVersion2Variants(String version) {
        Map<String, Object> props = new HashMap<>();
        props.put(SchemaResolverConfig.REGISTRY_URL, "http://apicurio:8081");
        props.put(SchemaResolverConfig.REGISTRY_URL_VERSION, version);

        RegistryClientFacade facade = RegistryClientFacadeFactory.create(new SchemaResolverConfig(props));
        assertInstanceOf(RegistryClientFacadeImpl_v2.class, facade);
    }

    @Test
    void testCreateClientWithExplicitUrlVersion3() {
        Map<String, Object> props = new HashMap<>();
        props.put(SchemaResolverConfig.REGISTRY_URL, "http://apicurio:8081/apis/registry/v2");
        props.put(SchemaResolverConfig.REGISTRY_URL_VERSION, "3");

        RegistryClientFacade facade = RegistryClientFacadeFactory.create(new SchemaResolverConfig(props));
        assertInstanceOf(RegistryClientFacadeImpl.class, facade);
    }

    @ParameterizedTest
    @ValueSource(strings = {"V3", "v3", "3.0", " 3 ", "3 "})
    void testCreateClientWithExplicitUrlVersion3Variants(String version) {
        Map<String, Object> props = new HashMap<>();
        props.put(SchemaResolverConfig.REGISTRY_URL, "http://apicurio:8081/apis/registry/v2");
        props.put(SchemaResolverConfig.REGISTRY_URL_VERSION, version);

        RegistryClientFacade facade = RegistryClientFacadeFactory.create(new SchemaResolverConfig(props));
        assertInstanceOf(RegistryClientFacadeImpl.class, facade);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void testCreateClientWithEmptyUrlVersionFallsBackToAutoDetect(String version) {
        Map<String, Object> props = new HashMap<>();
        props.put(SchemaResolverConfig.REGISTRY_URL, "http://apicurio:8081/apis/registry/v2");
        props.put(SchemaResolverConfig.REGISTRY_URL_VERSION, version);

        RegistryClientFacade facade = RegistryClientFacadeFactory.create(new SchemaResolverConfig(props));
        assertInstanceOf(RegistryClientFacadeImpl_v2.class, facade);
    }

    @Test
    void testCreateClientAutoDetectV2FromUrl() {
        Map<String, Object> props = new HashMap<>();
        props.put(SchemaResolverConfig.REGISTRY_URL, "http://apicurio:8081/apis/registry/v2");

        RegistryClientFacade facade = RegistryClientFacadeFactory.create(new SchemaResolverConfig(props));
        assertInstanceOf(RegistryClientFacadeImpl_v2.class, facade);
    }

    @Test
    void testCreateClientDefaultToV3() {
        Map<String, Object> props = new HashMap<>();
        props.put(SchemaResolverConfig.REGISTRY_URL, "http://apicurio:8081");

        RegistryClientFacade facade = RegistryClientFacadeFactory.create(new SchemaResolverConfig(props));
        assertInstanceOf(RegistryClientFacadeImpl.class, facade);
    }

    @Test
    void testBuildClientOptionsRetryDefaultsMatchLegacyHardcodedBehavior() {
        Map<String, Object> originals = new HashMap<>();
        originals.put(SchemaResolverConfig.REGISTRY_URL, "http://localhost:8080/apis/registry/v3");

        SchemaResolverConfig config = new SchemaResolverConfig(originals);
        RegistryClientOptions options = RegistryClientFacadeFactory.buildClientOptions(config, null);

        Assertions.assertTrue(options.isRetryEnabled());
        Assertions.assertEquals(3, options.getMaxRetryAttempts());
        Assertions.assertEquals(250L, options.getRetryDelayMs());
        Assertions.assertEquals(2.0, options.getBackoffMultiplier());
        Assertions.assertEquals(10000L, options.getMaxRetryDelayMs());
    }

    @Test
    void testBuildClientOptionsRetryCustomValues() {
        Map<String, Object> originals = new HashMap<>();
        originals.put(SchemaResolverConfig.REGISTRY_URL, "http://localhost:8080/apis/registry/v3");
        originals.put(SchemaResolverConfig.CLIENT_RETRY_MAX_ATTEMPTS, 7L);
        originals.put(SchemaResolverConfig.CLIENT_RETRY_DELAY_MS, 100L);
        originals.put(SchemaResolverConfig.CLIENT_RETRY_BACKOFF_MULTIPLIER, "1.75");
        originals.put(SchemaResolverConfig.CLIENT_RETRY_MAX_DELAY_MS, 5000L);

        SchemaResolverConfig config = new SchemaResolverConfig(originals);
        RegistryClientOptions options = RegistryClientFacadeFactory.buildClientOptions(config, null);

        Assertions.assertTrue(options.isRetryEnabled());
        Assertions.assertEquals(7, options.getMaxRetryAttempts());
        Assertions.assertEquals(100L, options.getRetryDelayMs());
        Assertions.assertEquals(1.75, options.getBackoffMultiplier());
        Assertions.assertEquals(5000L, options.getMaxRetryDelayMs());
    }

    @Test
    void testBuildClientOptionsRequestTimeoutDefaults() {
        Map<String, Object> originals = new HashMap<>();
        originals.put(SchemaResolverConfig.REGISTRY_URL, "http://localhost:8080/apis/registry/v3");

        SchemaResolverConfig config = new SchemaResolverConfig(originals);
        RegistryClientOptions options = RegistryClientFacadeFactory.buildClientOptions(config, null);

        Assertions.assertEquals(60000L, options.getConnectTimeoutMs());
        Assertions.assertEquals(60000L, options.getReadIdleTimeoutMs());
    }

    @Test
    void testBuildClientOptionsRequestTimeoutCustomValues() {
        Map<String, Object> originals = new HashMap<>();
        originals.put(SchemaResolverConfig.REGISTRY_URL, "http://localhost:8080/apis/registry/v3");
        originals.put(SchemaResolverConfig.HTTP_CONNECT_TIMEOUT_MS, "5000");
        originals.put(SchemaResolverConfig.HTTP_READ_TIMEOUT_MS, 15000L);

        SchemaResolverConfig config = new SchemaResolverConfig(originals);
        RegistryClientOptions options = RegistryClientFacadeFactory.buildClientOptions(config, null);

        Assertions.assertEquals(5000L, options.getConnectTimeoutMs());
        Assertions.assertEquals(15000L, options.getReadIdleTimeoutMs());
    }

    @ParameterizedTest
    @ValueSource(strings = {SchemaResolverConfig.HTTP_CONNECT_TIMEOUT_MS, SchemaResolverConfig.HTTP_READ_TIMEOUT_MS})
    void testBuildClientOptionsRequestTimeoutDisabledByZero(String property) {
        Map<String, Object> originals = new HashMap<>();
        originals.put(SchemaResolverConfig.REGISTRY_URL, "http://localhost:8080/apis/registry/v3");
        originals.put(property, 0L);

        SchemaResolverConfig config = new SchemaResolverConfig(originals);
        RegistryClientOptions options = RegistryClientFacadeFactory.buildClientOptions(config, null);

        // -1 is RegistryClientOptions' "not configured" value: each adapter keeps its own default.
        Assertions.assertEquals(-1L, options.getConnectTimeoutMs());
        Assertions.assertEquals(-1L, options.getReadIdleTimeoutMs());
    }

    @ParameterizedTest
    @CsvSource({
            "0, 60000, " + SchemaResolverConfig.HTTP_CONNECT_TIMEOUT_MS,
            "60000, 0, " + SchemaResolverConfig.HTTP_READ_TIMEOUT_MS,
            "0, 0, " + SchemaResolverConfig.HTTP_CONNECT_TIMEOUT_MS + " and "
                    + SchemaResolverConfig.HTTP_READ_TIMEOUT_MS
    })
    void testRequestTimeoutDisabledWarningNamesZeroProperty(long connectTimeoutMs, long readTimeoutMs,
            String expected) {
        Map<String, Object> originals = new HashMap<>();
        originals.put(SchemaResolverConfig.REGISTRY_URL, "http://localhost:8080/apis/registry/v3");
        originals.put(SchemaResolverConfig.HTTP_CONNECT_TIMEOUT_MS, connectTimeoutMs);
        originals.put(SchemaResolverConfig.HTTP_READ_TIMEOUT_MS, readTimeoutMs);

        List<String> warnings = new CopyOnWriteArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord logRecord) {
                if (logRecord.getLevel() == Level.WARNING) {
                    warnings.add(new SimpleFormatter().formatMessage(logRecord));
                }
            }

            @Override
            public void flush() {
                // nothing buffered
            }

            @Override
            public void close() {
                // nothing to close
            }
        };
        Logger logger = Logger.getLogger(RegistryClientFacadeFactory.class.getSimpleName());
        logger.addHandler(handler);
        try {
            RegistryClientFacadeFactory.buildClientOptions(new SchemaResolverConfig(originals), null);
        } finally {
            logger.removeHandler(handler);
        }

        Assertions.assertTrue(warnings.stream().anyMatch(w -> w.contains("because " + expected + " is set to 0")),
                "Unexpected warnings: " + warnings);
    }

    @Test
    void testBuildClientOptionsRequestTimeoutRejectsNegative() {
        Map<String, Object> originals = new HashMap<>();
        originals.put(SchemaResolverConfig.REGISTRY_URL, "http://localhost:8080/apis/registry/v3");
        originals.put(SchemaResolverConfig.HTTP_READ_TIMEOUT_MS, -1L);

        SchemaResolverConfig config = new SchemaResolverConfig(originals);

        IllegalArgumentException ex = Assertions.assertThrows(IllegalArgumentException.class,
                () -> RegistryClientFacadeFactory.buildClientOptions(config, null));
        Assertions.assertTrue(ex.getMessage().contains(SchemaResolverConfig.HTTP_READ_TIMEOUT_MS),
                ex.getMessage());
    }

    @Test
    void testBuildClientOptionsRetryDisabled() {
        Map<String, Object> originals = new HashMap<>();
        originals.put(SchemaResolverConfig.REGISTRY_URL, "http://localhost:8080/apis/registry/v3");
        originals.put(SchemaResolverConfig.CLIENT_RETRY_ENABLED, false);
        // These should be ignored because retry is disabled.
        originals.put(SchemaResolverConfig.CLIENT_RETRY_MAX_ATTEMPTS, 99L);

        SchemaResolverConfig config = new SchemaResolverConfig(originals);
        RegistryClientOptions options = RegistryClientFacadeFactory.buildClientOptions(config, null);

        Assertions.assertFalse(options.isRetryEnabled());
    }

    @Test
    void testBuildClientOptionsJks() {
        Map<String, Object> originals = new HashMap<>();
        originals.put(SchemaResolverConfig.REGISTRY_URL, "http://localhost:8080/apis/registry/v3");
        originals.put(SchemaResolverConfig.TLS_TRUSTSTORE_LOCATION, "/path/to/truststore.jks");
        originals.put(SchemaResolverConfig.TLS_TRUSTSTORE_PASSWORD, "trustpassword");
        originals.put(SchemaResolverConfig.TLS_TRUSTSTORE_TYPE, "JKS");
        originals.put(SchemaResolverConfig.TLS_KEYSTORE_LOCATION, "/path/to/keystore.jks");
        originals.put(SchemaResolverConfig.TLS_KEYSTORE_PASSWORD, "keypassword");
        originals.put(SchemaResolverConfig.TLS_KEYSTORE_TYPE, "JKS");

        SchemaResolverConfig config = new SchemaResolverConfig(originals);
        RegistryClientOptions options = RegistryClientFacadeFactory.buildClientOptions(config, null);

        Assertions.assertEquals(TrustStoreType.JKS, options.getTrustStoreType());
        Assertions.assertEquals("/path/to/truststore.jks", options.getTrustStorePath());
        Assertions.assertEquals("trustpassword", options.getTrustStorePassword());

        Assertions.assertEquals(KeyStoreType.JKS, options.getKeyStoreType());
        Assertions.assertEquals("/path/to/keystore.jks", options.getKeyStorePath());
        Assertions.assertEquals("keypassword", options.getKeyStorePassword());
    }

    @Test
    void testBuildClientOptionsPkcs12() {
        Map<String, Object> originals = new HashMap<>();
        originals.put(SchemaResolverConfig.REGISTRY_URL, "http://localhost:8080/apis/registry/v3");
        originals.put(SchemaResolverConfig.TLS_TRUSTSTORE_LOCATION, "/path/to/truststore.p12");
        originals.put(SchemaResolverConfig.TLS_TRUSTSTORE_PASSWORD, "trustpassword");
        originals.put(SchemaResolverConfig.TLS_TRUSTSTORE_TYPE, "PKCS12");
        originals.put(SchemaResolverConfig.TLS_KEYSTORE_LOCATION, "/path/to/keystore.p12");
        originals.put(SchemaResolverConfig.TLS_KEYSTORE_PASSWORD, "keypassword");
        originals.put(SchemaResolverConfig.TLS_KEYSTORE_TYPE, "PKCS12");

        SchemaResolverConfig config = new SchemaResolverConfig(originals);
        RegistryClientOptions options = RegistryClientFacadeFactory.buildClientOptions(config, null);

        Assertions.assertEquals(TrustStoreType.PKCS12, options.getTrustStoreType());
        Assertions.assertEquals("/path/to/truststore.p12", options.getTrustStorePath());
        Assertions.assertEquals("trustpassword", options.getTrustStorePassword());

        Assertions.assertEquals(KeyStoreType.PKCS12, options.getKeyStoreType());
        Assertions.assertEquals("/path/to/keystore.p12", options.getKeyStorePath());
        Assertions.assertEquals("keypassword", options.getKeyStorePassword());
    }

    @Test
    void testBuildClientOptionsPemFilePaths() {
        Map<String, Object> originals = new HashMap<>();
        originals.put(SchemaResolverConfig.REGISTRY_URL, "http://localhost:8080/apis/registry/v3");
        originals.put(SchemaResolverConfig.TLS_TRUSTSTORE_LOCATION, "/path/to/truststore.pem");
        originals.put(SchemaResolverConfig.TLS_TRUSTSTORE_TYPE, "PEM");
        originals.put(SchemaResolverConfig.TLS_KEYSTORE_LOCATION, "/path/to/keystore.pem");
        originals.put(SchemaResolverConfig.TLS_KEYSTORE_TYPE, "PEM");
        originals.put(SchemaResolverConfig.TLS_CLIENT_KEY, "/path/to/client.key");

        SchemaResolverConfig config = new SchemaResolverConfig(originals);
        RegistryClientOptions options = RegistryClientFacadeFactory.buildClientOptions(config, null);

        Assertions.assertEquals(TrustStoreType.PEM, options.getTrustStoreType());
        Assertions.assertArrayEquals(new String[]{"/path/to/truststore.pem"}, options.getPemCertPaths());

        Assertions.assertEquals(KeyStoreType.PEM, options.getKeyStoreType());
        Assertions.assertEquals("/path/to/keystore.pem", options.getPemClientCertPath());
        Assertions.assertEquals("/path/to/client.key", options.getPemClientKeyPath());
    }

    @Test
    void testBuildClientOptionsPemContent() {
        String certContent = "-----BEGIN CERTIFICATE-----\ncert-body\n-----END CERTIFICATE-----";
        String keyContent = "-----BEGIN PRIVATE KEY-----\nkey-body\n-----END PRIVATE KEY-----";

        Map<String, Object> originals = new HashMap<>();
        originals.put(SchemaResolverConfig.REGISTRY_URL, "http://localhost:8080/apis/registry/v3");
        originals.put(SchemaResolverConfig.TLS_CLIENT_CERTIFICATE, certContent);
        originals.put(SchemaResolverConfig.TLS_CLIENT_KEY, keyContent);

        SchemaResolverConfig config = new SchemaResolverConfig(originals);
        RegistryClientOptions options = RegistryClientFacadeFactory.buildClientOptions(config, null);

        Assertions.assertEquals(KeyStoreType.PEM, options.getKeyStoreType());
        Assertions.assertEquals(certContent, options.getPemClientCertContent());
        Assertions.assertEquals(keyContent, options.getPemClientKeyContent());
    }

    @Test
    void testBuildClientOptionsPemMixedCertPathKeyContent() throws IOException {
        Path tempCertFile = Files.createTempFile("client-cert", ".pem");
        String certContent = "-----BEGIN CERTIFICATE-----\ninline-cert\n-----END CERTIFICATE-----";
        Files.writeString(tempCertFile, certContent);

        String keyContent = "-----BEGIN PRIVATE KEY-----\ninline-key\n-----END PRIVATE KEY-----";

        try {
            Map<String, Object> originals = new HashMap<>();
            originals.put(SchemaResolverConfig.REGISTRY_URL, "http://localhost:8080/apis/registry/v3");
            originals.put(SchemaResolverConfig.TLS_CLIENT_CERTIFICATE, tempCertFile.toString()); // path
            originals.put(SchemaResolverConfig.TLS_CLIENT_KEY, keyContent); // inline content

            SchemaResolverConfig config = new SchemaResolverConfig(originals);
            RegistryClientOptions options = RegistryClientFacadeFactory.buildClientOptions(config, null);

            Assertions.assertEquals(KeyStoreType.PEM, options.getKeyStoreType());
            Assertions.assertEquals(certContent, options.getPemClientCertContent());
            Assertions.assertEquals(keyContent, options.getPemClientKeyContent());
        } finally {
            Files.deleteIfExists(tempCertFile);
        }
    }

    @Test
    void testBuildClientOptionsPemMixedCertContentKeyPath() throws IOException {
        String certContent = "-----BEGIN CERTIFICATE-----\ninline-cert\n-----END CERTIFICATE-----";

        Path tempKeyFile = Files.createTempFile("client-key", ".pem");
        String keyContent = "-----BEGIN PRIVATE KEY-----\ninline-key\n-----END PRIVATE KEY-----";
        Files.writeString(tempKeyFile, keyContent);

        try {
            Map<String, Object> originals = new HashMap<>();
            originals.put(SchemaResolverConfig.REGISTRY_URL, "http://localhost:8080/apis/registry/v3");
            originals.put(SchemaResolverConfig.TLS_CLIENT_CERTIFICATE, certContent); // inline content
            originals.put(SchemaResolverConfig.TLS_CLIENT_KEY, tempKeyFile.toString()); // path

            SchemaResolverConfig config = new SchemaResolverConfig(originals);
            RegistryClientOptions options = RegistryClientFacadeFactory.buildClientOptions(config, null);

            Assertions.assertEquals(KeyStoreType.PEM, options.getKeyStoreType());
            Assertions.assertEquals(certContent, options.getPemClientCertContent());
            Assertions.assertEquals(keyContent, options.getPemClientKeyContent());
        } finally {
            Files.deleteIfExists(tempKeyFile);
        }
    }

    @Test
    void testBuildClientOptionsInvalidKeystoreType() {
        Map<String, Object> originals = new HashMap<>();
        originals.put(SchemaResolverConfig.REGISTRY_URL, "http://localhost:8080/apis/registry/v3");
        originals.put(SchemaResolverConfig.TLS_KEYSTORE_LOCATION, "/path/to/keystore.jks");
        originals.put(SchemaResolverConfig.TLS_KEYSTORE_TYPE, "INVALID_TYPE");

        SchemaResolverConfig config = new SchemaResolverConfig(originals);
        Assertions.assertThrows(IllegalArgumentException.class, () -> {
            RegistryClientFacadeFactory.buildClientOptions(config, null);
        });
    }

    @Test
    void testBuildClientOptionsInvalidTruststoreType() {
        Map<String, Object> originals = new HashMap<>();
        originals.put(SchemaResolverConfig.REGISTRY_URL, "http://localhost:8080/apis/registry/v3");
        originals.put(SchemaResolverConfig.TLS_TRUSTSTORE_LOCATION, "/path/to/truststore.jks");
        originals.put(SchemaResolverConfig.TLS_TRUSTSTORE_TYPE, "INVALID_TYPE");

        SchemaResolverConfig config = new SchemaResolverConfig(originals);
        Assertions.assertThrows(IllegalArgumentException.class, () -> {
            RegistryClientFacadeFactory.buildClientOptions(config, null);
        });
    }

    @Test
    void testBuildClientOptionsPemMissingKey() {
        Map<String, Object> originals = new HashMap<>();
        originals.put(SchemaResolverConfig.REGISTRY_URL, "http://localhost:8080/apis/registry/v3");
        originals.put(SchemaResolverConfig.TLS_KEYSTORE_LOCATION, "/path/to/keystore.pem");
        originals.put(SchemaResolverConfig.TLS_KEYSTORE_TYPE, "PEM");
        // Missing TLS_CLIENT_KEY

        SchemaResolverConfig config = new SchemaResolverConfig(originals);
        Assertions.assertThrows(IllegalArgumentException.class, () -> {
            RegistryClientFacadeFactory.buildClientOptions(config, null);
        });
    }

    @Test
    void testBuildClientOptionsMissingClientKey() {
        Map<String, Object> originals = new HashMap<>();
        originals.put(SchemaResolverConfig.REGISTRY_URL, "http://localhost:8080/apis/registry/v3");
        originals.put(SchemaResolverConfig.TLS_CLIENT_CERTIFICATE, "-----BEGIN CERTIFICATE-----\ninline-cert\n-----END CERTIFICATE-----");
        // Missing TLS_CLIENT_KEY

        SchemaResolverConfig config = new SchemaResolverConfig(originals);
        IllegalArgumentException ex = Assertions.assertThrows(IllegalArgumentException.class, () -> {
            RegistryClientFacadeFactory.buildClientOptions(config, null);
        });
        Assertions.assertTrue(ex.getMessage().contains(SchemaResolverConfig.TLS_CLIENT_KEY));
    }

    @Test
    void testBuildClientOptionsMissingClientCertificate() {
        Map<String, Object> originals = new HashMap<>();
        originals.put(SchemaResolverConfig.REGISTRY_URL, "http://localhost:8080/apis/registry/v3");
        originals.put(SchemaResolverConfig.TLS_CLIENT_KEY, "-----BEGIN PRIVATE KEY-----\ninline-key\n-----END PRIVATE KEY-----");
        // Missing TLS_CLIENT_CERTIFICATE

        SchemaResolverConfig config = new SchemaResolverConfig(originals);
        IllegalArgumentException ex = Assertions.assertThrows(IllegalArgumentException.class, () -> {
            RegistryClientFacadeFactory.buildClientOptions(config, null);
        });
        Assertions.assertTrue(ex.getMessage().contains(SchemaResolverConfig.TLS_CLIENT_CERTIFICATE));
    }

    @Test
    void testBuildClientOptionsPemMalformedContent() {
        Map<String, Object> originals = new HashMap<>();
        originals.put(SchemaResolverConfig.REGISTRY_URL, "http://localhost:8080/apis/registry/v3");
        originals.put(SchemaResolverConfig.TLS_CLIENT_CERTIFICATE, "invalid-pem-without-header");
        originals.put(SchemaResolverConfig.TLS_CLIENT_KEY, "-----BEGIN PRIVATE KEY-----\nkey\n-----END PRIVATE KEY-----");

        SchemaResolverConfig config = new SchemaResolverConfig(originals);
        Assertions.assertThrows(IllegalArgumentException.class, () -> {
            RegistryClientFacadeFactory.buildClientOptions(config, null);
        });
    }

    @Test
    void testBuildClientOptionsPemFilePermissionError() throws IOException {
        Path tempCertFile = Files.createTempFile("client-cert", ".pem");
        String certContent = "-----BEGIN CERTIFICATE-----\ninline-cert\n-----END CERTIFICATE-----";
        Files.writeString(tempCertFile, certContent);

        // Make the file unreadable to simulate file permission errors
        tempCertFile.toFile().setReadable(false);

        String keyContent = "-----BEGIN PRIVATE KEY-----\ninline-key\n-----END PRIVATE KEY-----";

        try {
            Map<String, Object> originals = new HashMap<>();
            originals.put(SchemaResolverConfig.REGISTRY_URL, "http://localhost:8080/apis/registry/v3");
            originals.put(SchemaResolverConfig.TLS_CLIENT_CERTIFICATE, tempCertFile.toString()); // path (unreadable)
            originals.put(SchemaResolverConfig.TLS_CLIENT_KEY, keyContent); // inline content

            SchemaResolverConfig config = new SchemaResolverConfig(originals);
            Assertions.assertThrows(IllegalArgumentException.class, () -> {
                RegistryClientFacadeFactory.buildClientOptions(config, null);
            });
        } finally {
            tempCertFile.toFile().setReadable(true);
            Files.deleteIfExists(tempCertFile);
        }
    }

    @Test
    void testBuildClientOptionsPemPathWithDotDotIsNormalized() throws IOException {
        Path tempDir = Files.createTempDirectory("traversal-test");
        Path tempFile = Files.createTempFile(tempDir, "client-cert", ".pem");
        Files.writeString(tempFile, "-----BEGIN CERTIFICATE-----\ninline-cert\n-----END CERTIFICATE-----");

        // Construct a path that contains '..' but resolves to the existing file
        String traversalPath = tempDir.resolve("nonexistent-subdir").resolve("..").resolve(tempFile.getFileName()).toString();

        String keyContent = "-----BEGIN PRIVATE KEY-----\ninline-key\n-----END PRIVATE KEY-----";
        try {
            Map<String, Object> originals = new HashMap<>();
            originals.put(SchemaResolverConfig.REGISTRY_URL, "http://localhost:8080/apis/registry/v3");
            originals.put(SchemaResolverConfig.TLS_CLIENT_CERTIFICATE, traversalPath);
            originals.put(SchemaResolverConfig.TLS_CLIENT_KEY, keyContent);

            SchemaResolverConfig config = new SchemaResolverConfig(originals);
            // A file path from the application's configuration may contain '..', as in the SDK
            RegistryClientOptions options = RegistryClientFacadeFactory.buildClientOptions(config, null);
            Assertions.assertEquals(KeyStoreType.PEM, options.getKeyStoreType());
            Assertions.assertEquals("-----BEGIN CERTIFICATE-----\ninline-cert\n-----END CERTIFICATE-----",
                    options.getPemClientCertContent());
            Assertions.assertEquals(keyContent, options.getPemClientKeyContent());
        } finally {
            Files.deleteIfExists(tempFile);
            Files.deleteIfExists(tempDir);
        }
    }

    @Test
    void testBuildClientOptionsPemFilesWithDotDotAreNormalized() throws IOException {
        Path tempDir = Files.createTempDirectory("traversal-files-test");
        Path certFile = Files.createTempFile(tempDir, "client-cert", ".pem");
        Path keyFile = Files.createTempFile(tempDir, "client-key", ".pem");
        Files.writeString(certFile, "-----BEGIN CERTIFICATE-----\nfile-cert\n-----END CERTIFICATE-----");
        Files.writeString(keyFile, "-----BEGIN PRIVATE KEY-----\nfile-key\n-----END PRIVATE KEY-----");
        // Through a directory that does not exist: the operating system could not open this as given
        String certPath = tempDir.resolve("nonexistent-subdir").resolve("..").resolve(certFile.getFileName()).toString();
        String keyPath = tempDir.resolve("nonexistent-subdir").resolve("..").resolve(keyFile.getFileName()).toString();
        try {
            Map<String, Object> originals = new HashMap<>();
            originals.put(SchemaResolverConfig.REGISTRY_URL, "http://localhost:8080/apis/registry/v3");
            originals.put(SchemaResolverConfig.TLS_CLIENT_CERTIFICATE, certPath);
            originals.put(SchemaResolverConfig.TLS_CLIENT_KEY, keyPath);

            RegistryClientOptions options = RegistryClientFacadeFactory.buildClientOptions(
                    new SchemaResolverConfig(originals), null);
            Assertions.assertEquals(KeyStoreType.PEM, options.getKeyStoreType());
            Assertions.assertEquals(certFile.toString(), options.getPemClientCertPath());
            Assertions.assertEquals(keyFile.toString(), options.getPemClientKeyPath());
        } finally {
            Files.deleteIfExists(certFile);
            Files.deleteIfExists(keyFile);
            Files.deleteIfExists(tempDir);
        }
    }

    @Test
    void testBuildClientOptionsClasspathTraversalError() {
        Map<String, Object> originals = new HashMap<>();
        originals.put(SchemaResolverConfig.REGISTRY_URL, "http://localhost:8080/apis/registry/v3");
        originals.put(SchemaResolverConfig.TLS_CLIENT_CERTIFICATE, "classpath:certs/../../secret.pem");
        originals.put(SchemaResolverConfig.TLS_CLIENT_KEY, "-----BEGIN PRIVATE KEY-----\ninline-key\n-----END PRIVATE KEY-----");

        SchemaResolverConfig config = new SchemaResolverConfig(originals);
        IllegalArgumentException ex = Assertions.assertThrows(IllegalArgumentException.class,
                () -> RegistryClientFacadeFactory.buildClientOptions(config, null));
        Assertions.assertEquals("Path traversal detected: classpath:certs/../../secret.pem", ex.getMessage());
    }

    @Test
    void testBuildClientOptionsClasspathResolution() {
        Map<String, Object> originals = new HashMap<>();
        originals.put(SchemaResolverConfig.REGISTRY_URL, "http://localhost:8080/apis/registry/v3");
        originals.put(SchemaResolverConfig.TLS_TRUSTSTORE_LOCATION, "classpath:io/apicurio/registry/resolver/client/RegistryClientFacadeFactory.class");
        originals.put(SchemaResolverConfig.TLS_TRUSTSTORE_TYPE, "JKS");
        originals.put(SchemaResolverConfig.TLS_TRUSTSTORE_PASSWORD, "password");

        SchemaResolverConfig config = new SchemaResolverConfig(originals);
        RegistryClientOptions options = RegistryClientFacadeFactory.buildClientOptions(config, null);

        String path = options.getTrustStorePath();
        Assertions.assertNotNull(path);
        Assertions.assertTrue(Files.exists(Path.of(path)));
        Assertions.assertTrue(path.contains("apicurio-tls-"));
    }
}
