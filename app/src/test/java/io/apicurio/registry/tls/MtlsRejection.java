package io.apicurio.registry.tls;

import io.vertx.core.VertxException;

import javax.net.ssl.SSLException;
import java.io.IOException;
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

    private static final List<String> CLOSED_CONNECTION_MARKERS = List.of(
            "received no bytes", "connection reset", "closed", "broken pipe", "end of stream", "eof");

    private MtlsRejection() {
    }

    static void assertRefusedWithoutClientCertificate(Throwable thrown) {
        StringBuilder chain = new StringBuilder();
        for (Throwable t = thrown; t != null; t = t.getCause()) {
            if (t instanceof SSLException) {
                return;
            }
            if ((t instanceof IOException || t instanceof VertxException) && isClosedConnection(t)) {
                return;
            }
            chain.append("\n  ").append(t.getClass().getName()).append(": ").append(t.getMessage());
            if (t.getCause() == t) {
                break;
            }
        }
        fail("Expected the server to refuse the client without a certificate (TLS alert or closed "
                + "connection), got:" + chain);
    }

    private static boolean isClosedConnection(Throwable t) {
        String message = t.getMessage() == null ? "" : t.getMessage().toLowerCase(Locale.ROOT);
        return CLOSED_CONNECTION_MARKERS.stream().anyMatch(message::contains);
    }
}
