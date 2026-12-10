package io.apicurio.registry.tls;

import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import java.io.InputStream;
import java.net.URL;
import java.security.KeyStore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Verifies that apicurio.http.ssl.protocols applies when HTTPS is configured with the default Quarkus TLS
 * configuration (quarkus.tls.*), not only with quarkus.http.ssl.* (#11697). Without the alias the TLS
 * registry default, TLSv1.3 only, would apply and both assertions would be reversed.
 */
@QuarkusTest
@TestProfile(HttpSslTlsRegistryProtocolsTestProfile.class)
public class HttpSslTlsRegistryProtocolsTest {

    @TestHTTPResource(value = "/apis", tls = true)
    URL httpsUrl;

    @Test
    void configuredProtocolIsAccepted() throws Exception {
        assertEquals("TLSv1.2", handshake("TLSv1.2"));
    }

    @Test
    void protocolOutsideTheConfiguredListIsRejected() {
        assertThrows(SSLException.class, () -> handshake("TLSv1.3"));
    }

    private String handshake(String protocol) throws Exception {
        SSLContext context = SSLContext.getInstance(protocol);
        context.init(null, trustRegistryCertificate().getTrustManagers(), null);
        try (SSLSocket socket = (SSLSocket) context.getSocketFactory()
                .createSocket(httpsUrl.getHost(), httpsUrl.getPort())) {
            socket.setSoTimeout(10_000);
            socket.setEnabledProtocols(new String[] { protocol });
            socket.startHandshake();
            return socket.getSession().getProtocol();
        }
    }

    private TrustManagerFactory trustRegistryCertificate() throws Exception {
        KeyStore trustStore = KeyStore.getInstance("JKS");
        try (InputStream is = getClass().getClassLoader().getResourceAsStream("tls/registry-truststore.jks")) {
            assertNotNull(is, "Truststore file not found");
            trustStore.load(is, "registrytest".toCharArray());
        }
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trustStore);
        return tmf;
    }
}
