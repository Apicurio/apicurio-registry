package io.apicurio.registry.tls;

import io.vertx.core.VertxException;

import javax.net.ssl.SSLException;
import java.io.EOFException;
import java.io.IOException;
import java.net.SocketException;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * Asserts that a request without a client certificate was refused by a server that requires one.
 *
 * <p>In TLS 1.3 the client finishes its side of the handshake before the server checks the client
 * certificate, so the refusal reaches the client in one of two ways, depending on timing: as the
 * {@code certificate_required} alert (an {@link SSLException}), or as a connection the server already
 * closed when the client reads the response. Both mean the server refused the client (#11699).
 */
final class MtlsRejection {

    // Specific enough to trust on any IOException.
    private static final List<String> CLOSED_CONNECTION_MARKERS = List.of(
            "received no bytes", "connection reset", "broken pipe", "end of stream");

    // Too generic for an arbitrary IOException ("Stream closed", "Unexpected EOF in keystore"), so
    // only trusted on socket-level exceptions, EOFException and Vert.x connection failures (the JDK
    // HttpClient reports a server-closed connection as "EOFException: EOF reached while reading").
    private static final List<String> SOCKET_CLOSED_MARKERS = List.of("closed", "eof");

    private MtlsRejection() {
    }

    static void assertRefusedWithoutClientCertificate(Throwable thrown) {
        StringBuilder chain = new StringBuilder();
        for (Throwable t = thrown; t != null; t = t.getCause()) {
            if (t instanceof SSLException) {
                return;
            }
            if (isClosedConnection(t)) {
                return;
            }
            chain.append("\n  ").append(t.getClass().getName()).append(": ").append(t.getMessage());
        }
        fail("Expected the server to refuse the client without a certificate (TLS alert or closed "
                + "connection), got:" + chain);
    }

    private static boolean isClosedConnection(Throwable t) {
        String message = t.getMessage() == null ? "" : t.getMessage().toLowerCase(Locale.ROOT);
        if (t instanceof SocketException || t instanceof EOFException || t instanceof VertxException) {
            if (SOCKET_CLOSED_MARKERS.stream().anyMatch(message::contains)) {
                return true;
            }
        }
        if (t instanceof IOException || t instanceof VertxException) {
            return CLOSED_CONNECTION_MARKERS.stream().anyMatch(message::contains);
        }
        return false;
    }
}
