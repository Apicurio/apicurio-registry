package io.apicurio.registry.agents.inventory;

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
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A stand-in for the Google Cloud Agent Registry API v1 list method: it serves the pages set for a
 * location, records the Authorization header of each request per location, and answers with the
 * status set for a location instead, when there is one. A location with nothing set gets 404, as
 * the real API answers for an unknown location.
 * <p>
 * It listens on one loopback port for the whole test JVM, so the test profile can point the
 * registry at it before Quarkus starts. Each test class uses its own locations and resets them.
 * <p>
 * The test profiles and the tests load this class through different class loaders, one per Quarkus
 * restart, so a static instance would not be shared. The first use in the JVM starts the server and
 * records its port in a system property; every other use, in any class loader, finds the port there
 * and sets and reads the stub's state through its {@code /_stub/} control endpoints.
 */
public final class GoogleAgentRegistryStub {

    private static final String PORT_PROPERTY = GoogleAgentRegistryStub.class.getName() + ".port";
    private static final Pattern LIST_PATH = Pattern.compile("/v1/(.+)/agents");
    private static final Pattern PAGE_TOKEN = Pattern.compile("pageToken=page-(\\d+)");
    // Separates the pages of a control request body, and the Authorization headers of its response
    private static final String SEPARATOR = "\u0000";
    // Longer than the registry's timeout in the test profile
    private static final long STALL_MILLIS = 10_000;
    private static final HttpClient CONTROL = HttpClient.newHttpClient();

    // The state of the server, used only by the instance that started it
    private final Map<String, List<String>> authorizations = new ConcurrentHashMap<>();
    private final Map<String, List<String>> pages = new ConcurrentHashMap<>();
    private final Map<String, Integer> statuses = new ConcurrentHashMap<>();
    private final Set<String> stalled = ConcurrentHashMap.newKeySet();

    private final int port;

    private GoogleAgentRegistryStub(int port) {
        this.port = port;
    }

    static GoogleAgentRegistryStub get() {
        return new GoogleAgentRegistryStub(port());
    }

    static String url() {
        return "http://127.0.0.1:" + port();
    }

    private static int port() {
        synchronized (System.getProperties()) {
            String port = System.getProperty(PORT_PROPERTY);
            if (port == null) {
                port = String.valueOf(new GoogleAgentRegistryStub(0).start());
                System.setProperty(PORT_PROPERTY, port);
            }
            return Integer.parseInt(port);
        }
    }

    private int start() {
        HttpServer server;
        try {
            // Port 0: the system picks a free port and the server holds it from the start.
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/v1/", this::handle);
        server.createContext("/_stub/", this::control);
        // A pool, so a stalled response does not hold up the next request.
        server.setExecutor(Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "google-agent-registry-stub");
            thread.setDaemon(true);
            return thread;
        }));
        server.start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> server.stop(0)));
        return server.getAddress().getPort();
    }

    /** Forgets everything set and recorded for the location. */
    void reset(String location) {
        send("reset", location, "");
    }

    /** Serves the given list responses for the location, one per page, in order. */
    void pages(String location, String... responses) {
        send("pages", location, String.join(SEPARATOR, responses));
    }

    /** Answers every list request for the location with this status. */
    void status(String location, int status) {
        send("status", location, String.valueOf(status));
    }

    /** Sends the response headers for the location, then never sends the body. */
    void stall(String location) {
        send("stall", location, "");
    }

    /** The Authorization header of each request for the location, "null" when there was none. */
    List<String> authorizations(String location) {
        String body = send("authorizations", location, "");
        return body.isEmpty() ? List.of() : Arrays.asList(body.split(SEPARATOR, -1));
    }

    private String send(String action, String location, String body) {
        URI uri = URI.create("http://127.0.0.1:" + port + "/_stub/" + action + "?location="
                + URLEncoder.encode(location, StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(uri)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> response = CONTROL.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                throw new IllegalStateException("The stub rejected " + action + ": " + response.statusCode());
            }
            return response.body();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private void control(HttpExchange exchange) throws IOException {
        String action = exchange.getRequestURI().getPath().substring("/_stub/".length());
        String query = exchange.getRequestURI().getRawQuery();
        String location = URLDecoder.decode(query.substring("location=".length()), StandardCharsets.UTF_8);
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String answer = "";
        switch (action) {
            case "reset" -> {
                stalled.remove(location);
                authorizations.remove(location);
                pages.remove(location);
                statuses.remove(location);
            }
            case "pages" -> {
                statuses.remove(location);
                pages.put(location, List.of(body.split(SEPARATOR, -1)));
            }
            case "status" -> statuses.put(location, Integer.parseInt(body));
            case "stall" -> stalled.add(location);
            case "authorizations" -> answer = String.join(SEPARATOR,
                    authorizations.getOrDefault(location, List.of()));
            default -> {
                respond(exchange, 404, "");
                return;
            }
        }
        respond(exchange, 200, answer);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            Matcher path = LIST_PATH.matcher(exchange.getRequestURI().getPath());
            if (!path.matches()) {
                respond(exchange, 400, "{\"error\":{\"code\":400}}");
                return;
            }
            String location = path.group(1);
            authorizations.computeIfAbsent(location, l -> new CopyOnWriteArrayList<>())
                    .add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
            String query = exchange.getRequestURI().getQuery();
            Matcher token = PAGE_TOKEN.matcher(query == null ? "" : query);
            int page = token.find() ? Integer.parseInt(token.group(1)) : 0;
            if (stalled.contains(location)) {
                exchange.sendResponseHeaders(200, 0);
                exchange.getResponseBody().write('{');
                exchange.getResponseBody().flush();
                Thread.sleep(STALL_MILLIS);
                exchange.close();
                return;
            }
            Integer status = statuses.get(location);
            List<String> responses = pages.get(location);
            if (status != null || responses == null || page >= responses.size()) {
                int code = status != null ? status : 404;
                respond(exchange, code, "{\"error\":{\"code\":" + code + "}}");
                return;
            }
            respond(exchange, 200, responses.get(page));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            exchange.close();
        } catch (RuntimeException e) {
            // Answer instead of leaving the client to time out, so a broken test fails clearly.
            respond(exchange, 500, "{\"error\":{\"code\":500}}");
        }
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
