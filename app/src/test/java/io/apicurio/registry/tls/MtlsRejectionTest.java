package io.apicurio.registry.tls;

import io.vertx.core.VertxException;
import org.junit.jupiter.api.Test;
import org.opentest4j.AssertionFailedError;

import javax.net.ssl.SSLHandshakeException;
import java.io.EOFException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketException;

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
    void acceptsSocketClosed() {
        assertDoesNotThrow(() -> MtlsRejection.assertRefusedWithoutClientCertificate(
                new RuntimeException(new SocketException("Socket closed"))));
    }

    @Test
    void acceptsJdkHttpClientEof() {
        assertDoesNotThrow(() -> MtlsRejection.assertRefusedWithoutClientCertificate(
                new RuntimeException(new EOFException("EOF reached while reading"))));
    }

    @Test
    void rejectsGenericIoExceptionMentioningClosed() {
        AssertionFailedError error = assertThrows(AssertionFailedError.class,
                () -> MtlsRejection.assertRefusedWithoutClientCertificate(
                        new RuntimeException(new IOException("Stream closed"))));
        assertTrue(error.getMessage().contains("java.io.IOException: Stream closed"));
    }

    @Test
    void rejectsGenericIoExceptionMentioningEof() {
        assertThrows(AssertionFailedError.class,
                () -> MtlsRejection.assertRefusedWithoutClientCertificate(
                        new IOException("Unexpected EOF in keystore")));
    }

    @Test
    void rejectsUnrelatedExceptionMentioningClosed() {
        assertThrows(AssertionFailedError.class,
                () -> MtlsRejection.assertRefusedWithoutClientCertificate(
                        new IllegalStateException("Client is closed")));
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
