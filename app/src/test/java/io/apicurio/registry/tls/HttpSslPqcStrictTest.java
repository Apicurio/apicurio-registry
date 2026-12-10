package io.apicurio.registry.tls;

import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import java.io.InputStream;
import java.net.URL;
import java.security.KeyStore;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies that quarkus.tls.pqc-enforcement-policy=strict, with HTTPS configured through the Quarkus TLS
 * registry as the operator does, admits clients offering hybrid post-quantum key exchange and refuses
 * classical-only clients. This is the documented way to require PQC on the HTTPS endpoint alone.
 *
 * <p>Under the strict policy, the HTTPS server refuses to start on a JVM without hybrid key exchange. The
 * condition is therefore evaluated before Quarkus starts: the class is skipped on such a JVM, unless
 * apicurio.test.pqc.required is set, in which case it runs and the failed startup fails it.
 */
@QuarkusTest
@TestProfile(HttpSslPqcStrictTestProfile.class)
@EnabledIf(value = "pqcSupportedOrRequired", disabledReason = "JVM does not support X25519MLKEM768")
public class HttpSslPqcStrictTest {

    private static final String HYBRID_GROUP = "X25519MLKEM768";

    @TestHTTPResource(value = "/apis", tls = true)
    URL httpsUrl;

    private SSLContext sslContext;

    static boolean pqcSupportedOrRequired() throws Exception {
        String[] defaultGroups = SSLContext.getDefault().getDefaultSSLParameters().getNamedGroups();
        boolean supported = defaultGroups != null && Arrays.asList(defaultGroups).contains(HYBRID_GROUP);
        return supported || Boolean.getBoolean("apicurio.test.pqc.required");
    }

    @BeforeEach
    void setUp() throws Exception {
        sslContext = SSLContext.getInstance("TLSv1.3");
        sslContext.init(null, trustRegistryCertificate().getTrustManagers(), null);
    }

    @Test
    void handshakeSucceedsWhenClientOffersOnlyHybridGroup() throws Exception {
        assertEquals("TLSv1.3", handshakeWithGroups(HYBRID_GROUP));
    }

    @Test
    void classicalOnlyClientIsRefused() {
        assertThrows(SSLException.class, () -> handshakeWithGroups("x25519", "secp256r1"));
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

}
