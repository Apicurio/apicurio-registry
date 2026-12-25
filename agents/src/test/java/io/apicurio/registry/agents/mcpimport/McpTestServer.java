package io.apicurio.registry.agents.mcpimport;

import io.vertx.core.Vertx;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.HttpServerOptions;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * A minimal MCP server for tests: the Streamable HTTP transport answering each request with a
 * single JSON response, supporting legacy ({@code initialize} handshake), modern (2026-07-28
 * stateless), dual-era, and protocol-version-mismatch modes.
 * <p>
 * Each test configures how it behaves through the public fields, which are read on every request.
 */
public final class McpTestServer implements AutoCloseable {

    private static final String MODERN_VERSION = "2026-07-28";
    private static final String META_PROTOCOL_VERSION = "io.modelcontextprotocol/protocolVersion";
    private static final String META_SERVER_INFO = "io.modelcontextprotocol/serverInfo";

    /**
     * Protocol era simulated by this server.
     */
    public enum Mode {
        /** Accepts only legacy initialize -> tools/list; rejects modern stateless requests with 4xx. */
        LEGACY_ONLY,
        /** Accepts only modern 2026-07-28 requests (server/discover, tools/list); rejects initialize with 400. */
        MODERN_ONLY,
        /** Accepts both modern 2026-07-28 stateless requests and legacy initialize -> tools/list. */
        DUAL_ERA,
        /** Modern server that rejects 2026-07-28 with UnsupportedProtocolVersionError (-32022). */
        VERSION_MISMATCH
    }

    /** The tools of each tools/list page, by cursor; the empty cursor is the first page. */
    public final Map<String, List<JsonObject>> pages = new ConcurrentHashMap<>();
    /** The cursor of the page after each page, by cursor. */
    public final Map<String, String> nextCursors = new ConcurrentHashMap<>();
    /** Headers of every request received. */
    public final List<Map<String, String>> receivedHeaders = new CopyOnWriteArrayList<>();
    /** JSON-RPC methods of every request received, in order. */
    public final List<String> receivedMethods = new CopyOnWriteArrayList<>();
    /** Requests received, of any kind. */
    public final AtomicInteger requests = new AtomicInteger();

    /** Protocol era simulated by this server; defaults to legacy for existing test compatibility. */
    public volatile Mode mode = Mode.LEGACY_ONLY;
    /** HTTP status sent by LEGACY_ONLY when rejecting a modern request. */
    public volatile int legacyRejectionStatus = 400;
    /** When true in LEGACY_ONLY, rejects modern requests with a non-modern JSON-RPC error. */
    public volatile boolean legacyJsonRpcErrorOnModern;
    /** JSON-RPC error code used when {@link #legacyJsonRpcErrorOnModern} is set. */
    public volatile int legacyJsonRpcErrorCode = -32000;
    /** Per request path overrides of {@link #mode}, for several endpoints on one origin. */
    public final Map<String, Mode> modeByPath = new ConcurrentHashMap<>();
    /** Supported versions advertised in VERSION_MISMATCH mode. */
    public volatile List<String> supportedVersions = List.of("2027-01-01");
    /** When true in modern responses, attaches serverInfo to tools/list _meta. */
    public volatile boolean includeServerInfoInToolsList = true;

    /** When set, every request is answered with this redirect target instead. */
    public volatile String redirectTo;
    /** When set, each response is held back this long. */
    public volatile long delayMillis;
    /** When set, each response is held back until this completes. */
    public volatile CompletableFuture<Void> release;
    /** When set, tools/list answers with a body padded to this many bytes. */
    public volatile int paddingBytes;
    /** When set, replaces the handling of tools/list entirely, given the cursor. */
    public volatile Function<String, JsonObject> listOverride;

    private final Vertx vertx = Vertx.vertx();
    private final HttpServer server;

    private final String scheme;
    private final String host;

    public McpTestServer() throws Exception {
        this(new HttpServerOptions(), "127.0.0.1");
    }

    /**
     * @param options for example with TLS, which makes {@link #url()} an HTTPS URL
     * @param host the host to listen on and to name in {@link #url()}
     */
    public McpTestServer(HttpServerOptions options, String host) throws Exception {
        this.scheme = options.isSsl() ? "https" : "http";
        this.host = host;
        server = vertx.createHttpServer(options).requestHandler(request -> request.body().onSuccess(body -> {
            requests.incrementAndGet();
            Map<String, String> headers = new ConcurrentHashMap<>();
            request.headers().forEach(h -> headers.put(h.getKey().toLowerCase(Locale.ROOT), h.getValue()));
            receivedHeaders.add(headers);
            HttpServerResponse response = request.response();
            if (redirectTo != null) {
                response.setStatusCode(307).putHeader("Location", redirectTo).end();
                return;
            }
            if (!"POST".equals(request.method().name())) {
                response.setStatusCode(405).end();
                return;
            }
            JsonObject message = body.toJsonObject();
            String method = message.getString("method");
            if (method != null) {
                receivedMethods.add(method);
            }
            boolean modernRequest = isModernRequest(headers, message);
            Mode currentMode = modeByPath.getOrDefault(request.path(), mode);
            Runnable send = buildResponse(currentMode, modernRequest, method, message, response);
            deliver(send);
        })).listen(0, host).toCompletionStage().toCompletableFuture().get(30, TimeUnit.SECONDS);
    }

    private Runnable buildResponse(Mode currentMode, boolean modernRequest, String method, JsonObject message,
            HttpServerResponse response) {
        return switch (currentMode) {
            case VERSION_MISMATCH -> handleVersionMismatch(modernRequest, message, response);
            case MODERN_ONLY -> handleModernOnly(modernRequest, method, message, response);
            case LEGACY_ONLY -> handleLegacyOnly(modernRequest, method, message, response);
            case DUAL_ERA -> modernRequest
                    ? handleModernRequest(method, message, response)
                    : handleLegacyRequest(method, message, response);
        };
    }

    private Runnable handleVersionMismatch(boolean modernRequest, JsonObject message, HttpServerResponse response) {
        if (!modernRequest) {
            return () -> response.setStatusCode(400).end();
        }
        String requested = requestedModernVersion(message);
        JsonObject errorData = new JsonObject()
                .put("supported", new JsonArray(supportedVersions))
                .put("requested", requested == null ? MODERN_VERSION : requested);
        JsonObject answer = new JsonObject()
                .put("jsonrpc", "2.0")
                .put("id", message.getValue("id"))
                .put("error", new JsonObject()
                        .put("code", -32022)
                        .put("message", "Unsupported protocol version")
                        .put("data", errorData));
        return () -> response.setStatusCode(400).putHeader("Content-Type", "application/json").end(answer.encode());
    }

    private Runnable handleModernOnly(boolean modernRequest, String method, JsonObject message,
            HttpServerResponse response) {
        if (!modernRequest || "initialize".equals(method)) {
            return () -> response.setStatusCode(400).end();
        }
        return handleModernRequest(method, message, response);
    }

    private Runnable handleLegacyOnly(boolean modernRequest, String method, JsonObject message,
            HttpServerResponse response) {
        if (modernRequest) {
            if (legacyJsonRpcErrorOnModern) {
                JsonObject answer = new JsonObject()
                        .put("jsonrpc", "2.0")
                        .put("id", message.getValue("id"))
                        .put("error", new JsonObject()
                                .put("code", legacyJsonRpcErrorCode)
                                .put("message", "Bad Request: Server not initialized"));
                return () -> response.setStatusCode(legacyRejectionStatus)
                        .putHeader("Content-Type", "application/json")
                        .end(answer.encode());
            }
            int status = legacyRejectionStatus;
            return () -> response.setStatusCode(status).end();
        }
        return handleLegacyRequest(method, message, response);
    }

    private Runnable handleModernRequest(String method, JsonObject message, HttpServerResponse response) {
        if (!message.containsKey("id")) {
            return () -> response.setStatusCode(202).end();
        }
        JsonObject result = switch (method) {
            case "server/discover" -> new JsonObject()
                    .put("supportedVersions", new JsonArray().add(MODERN_VERSION))
                    .put("capabilities", new JsonObject().put("tools", new JsonObject()))
                    .put("_meta", new JsonObject().put(META_SERVER_INFO, serverInfo()));
            case "tools/list" -> modernList(message.getJsonObject("params"));
            default -> null;
        };
        JsonObject answer = new JsonObject().put("jsonrpc", "2.0").put("id", message.getValue("id"));
        if (result == null) {
            answer.put("error", new JsonObject().put("code", -32601).put("message", "Method not found"));
            return () -> response.setStatusCode(404).putHeader("Content-Type", "application/json").end(answer.encode());
        }
        answer.put("result", result);
        return () -> response.putHeader("Content-Type", "application/json").end(answer.encode());
    }

    private Runnable handleLegacyRequest(String method, JsonObject message, HttpServerResponse response) {
        if (!message.containsKey("id")) {
            return () -> response.setStatusCode(202).end();
        }
        JsonObject result = switch (method) {
            case "initialize" -> new JsonObject()
                    .put("protocolVersion", message.getJsonObject("params").getString("protocolVersion"))
                    .put("capabilities", new JsonObject().put("tools", new JsonObject()))
                    .put("serverInfo", serverInfo());
            case "tools/list" -> list(message.getJsonObject("params"));
            default -> null;
        };
        JsonObject answer = new JsonObject().put("jsonrpc", "2.0").put("id", message.getValue("id"));
        if (result == null) {
            answer.put("error", new JsonObject().put("code", -32601).put("message", "not found"));
        } else {
            answer.put("result", result);
        }
        return () -> response.putHeader("Content-Type", "application/json").end(answer.encode());
    }

    private void deliver(Runnable send) {
        CompletableFuture<Void> gate = release;
        if (gate != null) {
            gate.whenComplete((v, e) -> vertx.runOnContext(x -> send.run()));
        } else if (delayMillis > 0) {
            vertx.setTimer(delayMillis, id -> send.run());
        } else {
            send.run();
        }
    }

    private static boolean isModernRequest(Map<String, String> headers, JsonObject message) {
        String method = message.getString("method");
        String headerMethod = headers.get("mcp-method");
        String headerVersion = headers.get("mcp-protocol-version");
        String metaVersion = requestedModernVersion(message);
        return method != null && method.equals(headerMethod)
                && MODERN_VERSION.equals(headerVersion)
                && MODERN_VERSION.equals(metaVersion);
    }

    private static String requestedModernVersion(JsonObject message) {
        JsonObject params = message.getJsonObject("params");
        if (params == null) {
            return null;
        }
        JsonObject meta = params.getJsonObject("_meta");
        return meta == null ? null : meta.getString(META_PROTOCOL_VERSION);
    }

    private static JsonObject serverInfo() {
        return new JsonObject().put("name", "test-server").put("version", "1.0.0");
    }

    private JsonObject modernList(JsonObject params) {
        JsonObject result = list(params);
        if (includeServerInfoInToolsList) {
            JsonObject meta = result.getJsonObject("_meta");
            if (meta == null) {
                meta = new JsonObject();
                result.put("_meta", meta);
            }
            meta.put(META_SERVER_INFO, serverInfo());
        }
        return result;
    }

    private JsonObject list(JsonObject params) {
        String cursor = params == null || params.getString("cursor") == null ? "" : params.getString("cursor");
        if (listOverride != null) {
            return listOverride.apply(cursor);
        }
        JsonObject result = new JsonObject().put("tools", new JsonArray(pages.getOrDefault(cursor, List.of())));
        if (nextCursors.containsKey(cursor)) {
            result.put("nextCursor", nextCursors.get(cursor));
        }
        if (paddingBytes > 0) {
            result.put("_meta", new JsonObject().put("padding", "x".repeat(paddingBytes)));
        }
        return result;
    }

    /** Lists exactly these tools, on one page. */
    public void tools(JsonObject... tools) {
        pages.clear();
        nextCursors.clear();
        pages.put("", List.of(tools));
    }

    public String url() {
        return url("/mcp");
    }

    /** The URL of this server with the given path, which every path serves. */
    public String url(String path) {
        return scheme + "://" + host + ":" + server.actualPort() + path;
    }

    public static JsonObject tool(String name, String queryType) {
        return new JsonObject().put("name", name).put("description", "The " + name + " tool")
                .put("inputSchema", new JsonObject().put("type", "object")
                        .put("properties", new JsonObject().put("query", new JsonObject().put("type", queryType)))
                        .put("required", new JsonArray().add("query")));
    }

    @Override
    public void close() {
        try {
            vertx.close().toCompletionStage().toCompletableFuture().get(30, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("The test MCP server did not stop", e);
        }
    }
}
