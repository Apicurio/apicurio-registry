package io.apicurio.registry.tls;

import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import java.io.InputStream;
import java.net.URL;
import java.security.KeyStore;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Verifies that the HTTPS endpoint negotiates post-quantum hybrid key exchange (X25519MLKEM768)
 * when the JVM supports it (JEP 527, JDK 25.0.5+ / 27+), and still accepts classical-only clients.
 */
@QuarkusTest
@TestProfile(HttpSslProtocolsTestProfile.class)
public class HttpSslPostQuantumKeyExchangeTest {

    private static final String HYBRID_GROUP = "X25519MLKEM768";

    @TestHTTPResource(value = "/apis", tls = true)
    URL httpsUrl;

    private SSLContext sslContext;

    @BeforeEach
    void setUp() throws Exception {
        sslContext = SSLContext.getInstance("TLSv1.3");
        sslContext.init(null, trustRegistryCertificate().getTrustManagers(), null);
        String[] defaultGroups = sslContext.getDefaultSSLParameters().getNamedGroups();
        requirePostQuantum(defaultGroups != null && Arrays.asList(defaultGroups).contains(HYBRID_GROUP),
                "JVM does not support " + HYBRID_GROUP);
    }

    @Test
    void handshakeSucceedsWhenClientOffersOnlyHybridGroup() throws Exception {
        assertEquals("TLSv1.3", handshakeWithGroups(HYBRID_GROUP));
    }

    @Test
    void handshakeFallsBackForClassicalOnlyClient() throws Exception {
        assertEquals("TLSv1.3", handshakeWithGroups("x25519", "secp256r1"));
    }

    private String handshakeWithGroups(String... groups) throws Exception {
        try (SSLSocket socket = (SSLSocket) sslContext.getSocketFactory()
                .createSocket(httpsUrl.getHost(), httpsUrl.getPort())) {
            socket.setSoTimeout(10_000);
            SSLParameters params = socket.getSSLParameters();
            params.setProtocols(new String[] { "TLSv1.3" });
            params.setNamedGroups(groups);
            socket.setSSLParameters(params);
            socket.startHandshake();
            assertTrue(socket.getSession().isValid());
            return socket.getSession().getProtocol();
        }
    }

    private TrustManagerFactory trustRegistryCertificate() throws Exception {
        KeyStore trustStore = KeyStore.getInstance("JKS");
        try (InputStream is = getClass().getClassLoader()
                .getResourceAsStream("tls/registry-truststore.jks")) {
            assertNotNull(is, "Truststore file not found");
            trustStore.load(is, "registrytest".toCharArray());
        }
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trustStore);
        return tmf;
    }

    private static void requirePostQuantum(boolean supported, String message) {
        if (Boolean.getBoolean("apicurio.test.pqc.required")) {
            assertTrue(supported, message);
        } else {
            assumeTrue(supported, message);
        }
    }
}
