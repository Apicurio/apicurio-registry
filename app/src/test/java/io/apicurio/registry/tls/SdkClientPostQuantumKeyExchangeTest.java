package io.apicurio.registry.tls;

import io.apicurio.registry.client.RegistryClientFactory;
import io.apicurio.registry.client.common.HttpAdapterType;
import io.apicurio.registry.client.common.RegistryClientOptions;
import io.apicurio.registry.rest.client.models.SystemInfo;
import io.vertx.core.Vertx;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Verifies that both Java SDK HTTP adapters (JDK and Vert.x) negotiate post-quantum hybrid key
 * exchange: they must reach a TLS server that only accepts the X25519MLKEM768 group. Skipped on
 * JVMs without JEP 527 (JDK 25.0.5+ / 27+).
 */
public class SdkClientPostQuantumKeyExchangeTest {

    private static final String HYBRID_GROUP = "X25519MLKEM768";
    private static final String PASSWORD = "registrytest";
    private static final int SOCKET_TIMEOUT_MS = 10_000;
    private static final String SYSTEM_INFO_JSON =
            "{\"name\":\"pq-test\",\"description\":\"hybrid-only\",\"version\":\"1\"}";

    private static SSLServerSocket serverSocket;
    private static ExecutorService serverExecutor;
    private static Vertx vertx;
    private static String truststorePath;

    @BeforeAll
    static void startHybridOnlyServer() throws Exception {
        SSLContext serverContext = SSLContext.getInstance("TLSv1.3");
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(loadKeyStore("tls/registry-keystore.jks"), PASSWORD.toCharArray());
        serverContext.init(kmf.getKeyManagers(), null, null);

        String[] groups = serverContext.getDefaultSSLParameters().getNamedGroups();
        requirePostQuantum(groups != null && Arrays.asList(groups).contains(HYBRID_GROUP),
                "JVM does not support " + HYBRID_GROUP);

        serverSocket = (SSLServerSocket) serverContext.getServerSocketFactory().createServerSocket(0);
        SSLParameters params = serverSocket.getSSLParameters();
        params.setProtocols(new String[] { "TLSv1.3" });
        params.setNamedGroups(new String[] { HYBRID_GROUP });
        serverSocket.setSSLParameters(params);

        serverExecutor = Executors.newCachedThreadPool();
        serverExecutor.submit(SdkClientPostQuantumKeyExchangeTest::acceptLoop);

        vertx = Vertx.vertx();
        truststorePath = SdkClientPostQuantumKeyExchangeTest.class.getClassLoader()
                .getResource("tls/registry-truststore.jks").getPath();
    }

    @AfterAll
    static void stopServer() throws Exception {
        if (serverSocket != null) {
            serverSocket.close();
        }
        if (serverExecutor != null) {
            serverExecutor.shutdownNow();
        }
        if (vertx != null) {
            vertx.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void jdkAdapterNegotiatesHybridKeyExchange() throws Exception {
        assertEquals("hybrid-only", systemInfo(HttpAdapterType.JDK).getDescription());
    }

    @Test
    void vertxAdapterNegotiatesHybridKeyExchange() throws Exception {
        assertEquals("hybrid-only", systemInfo(HttpAdapterType.VERTX).getDescription());
    }

    @Test
    void classicalOnlyClientIsRejected() throws Exception {
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(loadKeyStore("tls/registry-truststore.jks"));
        SSLContext clientContext = SSLContext.getInstance("TLSv1.3");
        clientContext.init(null, tmf.getTrustManagers(), null);

        try (SSLSocket socket = (SSLSocket) clientContext.getSocketFactory()
                .createSocket("localhost", serverSocket.getLocalPort())) {
            socket.setSoTimeout(SOCKET_TIMEOUT_MS);
            SSLParameters params = socket.getSSLParameters();
            params.setNamedGroups(new String[] { "x25519", "secp256r1" });
            socket.setSSLParameters(params);
            assertThrows(SSLException.class, socket::startHandshake);
        }
    }

    private static SystemInfo systemInfo(HttpAdapterType adapter) throws Exception {
        RegistryClientOptions options = RegistryClientOptions
                .create("https://localhost:" + serverSocket.getLocalPort() + "/apis/registry/v3")
                .httpAdapter(adapter)
                .trustStoreJks(truststorePath, PASSWORD);
        if (adapter == HttpAdapterType.VERTX) {
            options.vertx(vertx);
        }
        SystemInfo info = RegistryClientFactory.create(options).system().info().get();
        assertNotNull(info);
        return info;
    }

    private static void acceptLoop() {
        while (!serverSocket.isClosed()) {
            try {
                SSLSocket socket = (SSLSocket) serverSocket.accept();
                serverExecutor.submit(() -> respond(socket));
            } catch (SocketException e) {
                return;
            } catch (IOException e) {
                // Failed accept, keep serving
            }
        }
    }

    private static void respond(SSLSocket socket) {
        try (socket) {
            socket.setSoTimeout(SOCKET_TIMEOUT_MS);
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
            String line;
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                // Skip request line and headers
            }
            byte[] body = SYSTEM_INFO_JSON.getBytes(StandardCharsets.UTF_8);
            OutputStream out = socket.getOutputStream();
            out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                    + body.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write(body);
            out.flush();
        } catch (IOException e) {
            // Handshake rejected (e.g. classical-only client): nothing to respond
        }
    }

    private static KeyStore loadKeyStore(String resource) throws Exception {
        KeyStore keyStore = KeyStore.getInstance("JKS");
        try (InputStream is = SdkClientPostQuantumKeyExchangeTest.class.getClassLoader()
                .getResourceAsStream(resource)) {
            assertNotNull(is, resource + " not found");
            keyStore.load(is, PASSWORD.toCharArray());
        }
        return keyStore;
    }

    private static void requirePostQuantum(boolean supported, String message) {
        if (Boolean.getBoolean("apicurio.test.pqc.required")) {
            assertTrue(supported, message);
        } else {
            assumeTrue(supported, message);
        }
    }
}
