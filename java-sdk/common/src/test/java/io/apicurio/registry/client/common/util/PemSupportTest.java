package io.apicurio.registry.client.common.util;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PemSupportTest {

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

    private static final String CERT_TWO =
            "-----BEGIN CERTIFICATE-----\n" +
            "MIIBczCCARmgAwIBAgIUE4eJY2EfrCogsOtmUVX98QYll9cwCgYIKoZIzj0EAwIw\n" +
            "DjEMMAoGA1UEAwwDdHdvMCAXDTI2MTAwMTA3NTAzM1oYDzIxMjYwOTA3MDc1MDMz\n" +
            "WjAOMQwwCgYDVQQDDAN0d28wWTATBgcqhkjOPQIBBggqhkjOPQMBBwNCAASw12+e\n" +
            "f9GCwyAuj3NHHQegCYab2Gbca5Q+bnuK7+8YNnc8c7XGbb8GP9tIC+Sl2QrRJO8S\n" +
            "mPtHEJbRTBI2VJe5o1MwUTAdBgNVHQ4EFgQUL+6/cLSGluY7h1P68fOpNvvMZTIw\n" +
            "HwYDVR0jBBgwFoAUL+6/cLSGluY7h1P68fOpNvvMZTIwDwYDVR0TAQH/BAUwAwEB\n" +
            "/zAKBggqhkjOPQQDAgNIADBFAiEAjkRykpyovtV7Aixj7FCXrrwqWvN0E6C16bjm\n" +
            "nglFlT0CICrMuhm1T0D3H4RU7FbIR3EAaG1hlG9ge1EVkIytZHCe\n" +
            "-----END CERTIFICATE-----\n";

    private static final String EC_PRIVATE_KEY =
            "-----BEGIN PRIVATE KEY-----\n" +
            "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgPNlKTRPjJyEvbQLN\n" +
            "jwDN+T/2DVFlj3/mtAXGCXt2oTShRANCAAQ592DihCE+d22gKWqlPG5x4BNdpLP0\n" +
            "bhGIR7P2EQFer16eJ2gX2dttfOGJw0Si5JIB9nYiGyvgJ28aim7U1P4Y\n" +
            "-----END PRIVATE KEY-----\n";

    @Test
    void testParseSinglePemCertificate() throws Exception {
        List<X509Certificate> certs = PemSupport.parseCertificates(CERT_ONE);

        assertEquals(1, certs.size());
        assertEquals("CN=one", certs.get(0).getSubjectX500Principal().getName());
    }

    @Test
    void testParseMultiplePemCertificates() throws Exception {
        List<X509Certificate> certs = PemSupport.parseCertificates(CERT_ONE + CERT_TWO);

        assertEquals(2, certs.size());
        assertEquals("CN=one", certs.get(0).getSubjectX500Principal().getName());
        assertEquals("CN=two", certs.get(1).getSubjectX500Principal().getName());
    }

    @Test
    void testParsePemCertificatesWithCrlfLineEndings() throws Exception {
        String crlf = (CERT_ONE + CERT_TWO).replace("\n", "\r\n");

        List<X509Certificate> certs = PemSupport.parseCertificates(crlf);

        assertEquals(2, certs.size());
        assertEquals("CN=two", certs.get(1).getSubjectX500Principal().getName());
    }

    @Test
    void testParsePemPrivateKey() throws Exception {
        PrivateKey key = PemSupport.parsePrivateKey(
                EC_PRIVATE_KEY.replace("\n", "\r\n"));

        assertEquals("EC", key.getAlgorithm());
        assertEquals("PKCS#8", key.getFormat());
    }

    @Test
    void testParsePemPrivateKeyWithoutKeyThrows() {
        assertThrows(IllegalArgumentException.class, () ->
                PemSupport.parsePrivateKey(CERT_ONE));
    }

    @Test
    void testParsePemEd25519PrivateKey() throws Exception {
        PrivateKey generated = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPrivate();

        PrivateKey key = PemSupport.parsePrivateKey(toPem(generated));

        assertEquals("EdDSA", key.getAlgorithm());
        assertArrayEquals(generated.getEncoded(), key.getEncoded());
    }

    @Test
    void testParsePemMlDsaPrivateKey() throws Exception {
        PrivateKey generated = generateMlDsaKey();

        PrivateKey key = PemSupport.parsePrivateKey(toPem(generated));

        assertEquals("ML-DSA", key.getAlgorithm());
        assertArrayEquals(generated.getEncoded(), key.getEncoded());
    }

    @Test
    void testClientKeyStoreHoldsMlDsaKeyAndChain() throws Exception {
        PrivateKey generated = generateMlDsaKey();

        KeyStore keyStore = PemSupport.clientKeyStore(CERT_ONE, toPem(generated));

        PrivateKey stored = (PrivateKey) keyStore.getKey(PemSupport.CLIENT_KEY_ALIAS, new char[0]);
        assertEquals("ML-DSA", stored.getAlgorithm());
        assertEquals(1, keyStore.getCertificateChain(PemSupport.CLIENT_KEY_ALIAS).length);
    }

    @Test
    void testClientKeyStoreWithoutCertificateThrows() {
        assertThrows(IllegalArgumentException.class, () ->
                PemSupport.clientKeyStore("", EC_PRIVATE_KEY));
    }

    static PrivateKey generateMlDsaKey() throws Exception {
        try {
            return KeyPairGenerator.getInstance("ML-DSA-65").generateKeyPair().getPrivate();
        } catch (NoSuchAlgorithmException e) {
            requirePostQuantum(false, "ML-DSA requires JDK 24+");
            return null;
        }
    }

    static String toPem(PrivateKey key) {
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
