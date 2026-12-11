package io.apicurio.registry.agents.a2a.signature;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Serves JSON Web Key Sets for the signature verification tests, and counts the requests made for each
 * path, so tests can assert that a key set was fetched, or never was.
 * <p>
 * One server is started per test JVM on a loopback port, with its port published in a system property so
 * that {@code QuarkusTestProfile} (loaded by the JUnit classloader) and {@code @QuarkusTest} classes
 * (loaded by Quarkus's own classloader) share the same server and state. Each test class uses its own paths.
 * </p>
 */
public final class JwksStub {

    private static final String PORT_PROPERTY = "apicurio.test.jwks-stub.port";
    private static final String CONTROL_PREFIX = "/__control/";
    private static final Duration CONTROL_TIMEOUT = Duration.ofSeconds(5);
    private static final JwksStub INSTANCE = new JwksStub();

    private final int port;
    private final HttpServer server;
    private final HttpClient controlClient;
    private final Map<String, String> keySets = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> requests = new ConcurrentHashMap<>();
    private final Map<String, Long> trickleMillis = new ConcurrentHashMap<>();

    private JwksStub() {
        HttpServer started = null;
        int boundPort;
        synchronized (System.class) {
            String existing = System.getProperty(PORT_PROPERTY);
            if (existing != null) {
                boundPort = Integer.parseInt(existing);
            } else {
                try {
                    started = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
                started.createContext(CONTROL_PREFIX, this::handleControl);
                started.createContext("/", this::handle);
                started.setExecutor(Executors.newCachedThreadPool(runnable -> {
                    Thread thread = new Thread(runnable, "jwks-stub");
                    thread.setDaemon(true);
                    return thread;
                }));
                started.start();
                boundPort = started.getAddress().getPort();
                System.setProperty(PORT_PROPERTY, Integer.toString(boundPort));
                HttpServer toStop = started;
                Runtime.getRuntime().addShutdownHook(new Thread(() -> toStop.stop(0)));
            }
        }
        this.server = started;
        this.port = boundPort;
        this.controlClient = started == null
                ? HttpClient.newBuilder().connectTimeout(CONTROL_TIMEOUT).build()
                : null;
    }

    public static JwksStub get() {
        return INSTANCE;
    }

    public static int port() {
        return INSTANCE.port;
    }

    /** The URL of a path on the stub, with the host given (to test host allow-lists). */
    public static String url(String host, String path) {
        return "http://" + host + ":" + port() + path;
    }

    public static String url(String path) {
        return url("127.0.0.1", path);
    }

    /** Serves this key set at the path from now on. */
    public void serve(String path, String jwks) {
        if (server != null) {
            keySets.put(path, jwks);
        } else {
            control("PUT", "serve?path=" + encode(path), jwks);
        }
    }

    /**
     * Serves this key set at the path from now on, sending the headers at once and then one byte of the
     * body every {@code millisPerByte} milliseconds.
     */
    public void serveSlowly(String path, String jwks, long millisPerByte) {
        if (server != null) {
            keySets.put(path, jwks);
            trickleMillis.put(path, millisPerByte);
        } else {
            control("PUT", "serve-slowly?path=" + encode(path) + "&delay=" + millisPerByte, jwks);
        }
    }

    /** The number of requests received for the path since the last {@link #resetCount}. */
    public int requestCount(String path) {
        if (server != null) {
            AtomicInteger count = requests.get(path);
            return count == null ? 0 : count.get();
        }
        return Integer.parseInt(control("GET", "count?path=" + encode(path), null));
    }

    public void resetCount(String path) {
        if (server != null) {
            requests.remove(path);
        } else {
            control("DELETE", "count?path=" + encode(path), null);
        }
    }

    private String control(String method, String endpoint, String body) {
        HttpRequest.BodyPublisher publisher = body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8);
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + CONTROL_PREFIX + endpoint))
                .timeout(CONTROL_TIMEOUT)
                .method(method, publisher)
                .build();
        try {
            HttpResponse<String> response = controlClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                throw new IllegalStateException("JwksStub control " + method + " " + endpoint
                        + " returned " + response.statusCode());
            }
            return response.body();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted calling JwksStub control endpoint", e);
        }
    }

    private void handleControl(HttpExchange exchange) throws IOException {
        try {
            String action = exchange.getRequestURI().getPath().substring(CONTROL_PREFIX.length());
            String path = queryParam(exchange.getRequestURI().getRawQuery(), "path");
            String responseBody = "";
            if ("serve".equals(action)) {
                keySets.put(path, new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            } else if ("serve-slowly".equals(action)) {
                long delay = Long.parseLong(queryParam(exchange.getRequestURI().getRawQuery(), "delay"));
                keySets.put(path, new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                trickleMillis.put(path, delay);
            } else if ("count".equals(action) && "GET".equals(exchange.getRequestMethod())) {
                AtomicInteger count = requests.get(path);
                responseBody = Integer.toString(count == null ? 0 : count.get());
            } else if ("count".equals(action) && "DELETE".equals(exchange.getRequestMethod())) {
                requests.remove(path);
            } else {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) {
                exchange.getResponseBody().write(bytes);
            }
        } finally {
            exchange.close();
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String queryParam(String rawQuery, String name) {
        if (rawQuery == null) {
            return "";
        }
        String prefix = name + "=";
        for (String pair : rawQuery.split("&")) {
            if (pair.startsWith(prefix)) {
                return URLDecoder.decode(pair.substring(prefix.length()), StandardCharsets.UTF_8);
            }
        }
        return "";
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        requests.computeIfAbsent(path, p -> new AtomicInteger()).incrementAndGet();
        String body = keySets.get(path);
        byte[] bytes = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/jwk-set+json");
        exchange.sendResponseHeaders(body == null ? 404 : 200, bytes.length == 0 ? -1 : bytes.length);
        Long delay = trickleMillis.get(path);
        try {
            if (delay == null) {
                exchange.getResponseBody().write(bytes);
            } else {
                for (byte b : bytes) {
                    exchange.getResponseBody().write(b);
                    exchange.getResponseBody().flush();
                    Thread.sleep(delay);
                }
            }
        } catch (IOException e) {
            // The client gave up; nothing more to send.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            exchange.close();
        }
    }
}
