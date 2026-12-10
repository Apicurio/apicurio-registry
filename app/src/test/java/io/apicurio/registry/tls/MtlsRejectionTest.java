package io.apicurio.registry.tls;

import io.vertx.core.VertxException;
import org.junit.jupiter.api.Test;
import org.opentest4j.AssertionFailedError;

import javax.net.ssl.SSLHandshakeException;
import java.io.IOException;
import java.net.ConnectException;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MtlsRejectionTest {

    @Test
    void acceptsTlsAlert() {
        assertDoesNotThrow(() -> MtlsRejection.assertRefusedWithoutClientCertificate(
                new RuntimeException(new SSLHandshakeException("Received fatal alert: certificate_required"))));
    }

    @Test
    void acceptsConnectionClosedBeforeTheResponse() {
        assertDoesNotThrow(() -> MtlsRejection.assertRefusedWithoutClientCertificate(
                new RuntimeException(new IOException("HTTP/1.1 header parser received no bytes"))));
    }

    @Test
    void acceptsVertxConnectionClosed() {
        assertDoesNotThrow(() -> MtlsRejection.assertRefusedWithoutClientCertificate(
                new VertxException("Connection was closed")));
    }

    @Test
    void rejectsUnreachableServer() {
        AssertionFailedError error = assertThrows(AssertionFailedError.class,
                () -> MtlsRejection.assertRefusedWithoutClientCertificate(
                        new RuntimeException(new ConnectException("Connection refused"))));
        assertTrue(error.getMessage().contains("java.net.ConnectException: Connection refused"));
    }

    @Test
    void rejectsUnrelatedFailure() {
        assertThrows(AssertionFailedError.class,
                () -> MtlsRejection.assertRefusedWithoutClientCertificate(new IllegalStateException("boom")));
    }
}
