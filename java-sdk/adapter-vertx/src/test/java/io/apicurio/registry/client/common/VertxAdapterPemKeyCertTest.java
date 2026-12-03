package io.apicurio.registry.client.common;

import io.vertx.core.Vertx;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.net.ssl.KeyManager;
import javax.net.ssl.X509KeyManager;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.util.Base64;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Verifies that the Vert.x adapter loads PEM client keys of every algorithm the JVM supports,
 * not only the RSA and EC keys accepted by Vert.x {@code PemKeyCertOptions}.
 */
class VertxAdapterPemKeyCertTest {

    private static Vertx vertx;

    private static final String CERT_ONE =
            "-----BEGIN CERTIFICATE-----\n" +
            "MIIBdDCCARmgAwIBAgIUbOIMkZRdRfLiBHhKUVg/w1yOxIgwCgYIKoZIzj0EAwIw\n" +
            "DjEMMAoGA1UEAwwDb25lMCAXDTI2MTAwMTA3NTAzM1oYDzIxMjYwOTA3MDc1MDMz\n" +
            "WjAOMQwwCgYDVQQDDANvbmUwWTATBgcqhkjOPQIBBggqhkjOPQMBBwNCAAQ592Di\n" +
            "hCE+d22gKWqlPG5x4BNdpLP0bhGIR7P2EQFer16eJ2gX2dttfOGJw0Si5JIB9nYi\n" +
            "GyvgJ28aim7U1P4Yo1MwUTAdBgNVHQ4EFgQU6ybgtUgmr+8ky30EbY6F0jI1+mUw\n" +
            "HwYDVR0jBBgwFoAU6ybgtUgmr+8ky30EbY6F0jI1+mUwDwYDVR0TAQH/BAUwAwEB\n" +
            "/zAKBggqhkjOPQQDAgNJADBGAiEA7M4ALuqICDvbDqPf4NwiLjxm4EABcj8ZRnRo\n" +
            "987FMxwCIQDAJYPfGvhtpMg3TWgUv1w4PmH0KB0Z/2x1q2LuqdIMVQ==\n" +
            "-----END CERTIFICATE-----\n";

    private static final String EC_PRIVATE_KEY =
            "-----BEGIN PRIVATE KEY-----\n" +
            "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgPNlKTRPjJyEvbQLN\n" +
            "jwDN+T/2DVFlj3/mtAXGCXt2oTShRANCAAQ592DihCE+d22gKWqlPG5x4BNdpLP0\n" +
            "bhGIR7P2EQFer16eJ2gX2dttfOGJw0Si5JIB9nYiGyvgJ28aim7U1P4Y\n" +
            "-----END PRIVATE KEY-----\n";

    @BeforeAll
    static void startVertx() {
        vertx = Vertx.vertx();
    }

    @AfterAll
    static void closeVertx() throws Exception {
        vertx.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    @Test
    void loadsEcKey() throws Exception {
        assertEquals("EC", loadClientKey(EC_PRIVATE_KEY).getAlgorithm());
    }

    @Test
    void loadsEd25519Key() throws Exception {
        PrivateKey generated = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPrivate();

        PrivateKey loaded = loadClientKey(toPem(generated));

        assertEquals("EdDSA", loaded.getAlgorithm());
        assertArrayEquals(generated.getEncoded(), loaded.getEncoded());
    }

    @Test
    void loadsMlDsaKey() throws Exception {
        PrivateKey generated;
        try {
            generated = KeyPairGenerator.getInstance("ML-DSA-65").generateKeyPair().getPrivate();
        } catch (NoSuchAlgorithmException e) {
            requirePostQuantum(false, "ML-DSA requires JDK 24+");
            return;
        }

        PrivateKey loaded = loadClientKey(toPem(generated));

        assertEquals("ML-DSA", loaded.getAlgorithm());
        assertArrayEquals(generated.getEncoded(), loaded.getEncoded());
    }

    @Test
    void invalidKeyFailsFast() {
        RegistryClientOptions options = RegistryClientOptions.create("https://localhost:8443")
                .keystorePemContent(CERT_ONE, "-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----\n");

        assertThrows(RuntimeException.class, () -> VertxAdapterFactory.pemKeyCertOptions(options));
    }

    private static PrivateKey loadClientKey(String keyPem) throws Exception {
        RegistryClientOptions options = RegistryClientOptions.create("https://localhost:8443")
                .keystorePemContent(CERT_ONE, keyPem);

        KeyManager[] keyManagers = VertxAdapterFactory.pemKeyCertOptions(options)
                .getKeyManagerFactory(vertx).getKeyManagers();

        return ((X509KeyManager) keyManagers[0]).getPrivateKey("client");
    }

    private static String toPem(PrivateKey key) {
        return "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                        .encodeToString(key.getEncoded())
                + "\n-----END PRIVATE KEY-----\n";
    }

    private static void requirePostQuantum(boolean supported, String message) {
        if (Boolean.getBoolean("apicurio.test.pqc.required")) {
            assertTrue(supported, message);
        } else {
            assumeTrue(supported, message);
        }
    }
}
