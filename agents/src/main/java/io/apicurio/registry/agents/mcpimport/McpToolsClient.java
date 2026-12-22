package io.apicurio.registry.agents.mcpimport;

import io.apicurio.registry.agents.mcpimport.McpImportException.Reason;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.client.transport.McpHttpClientTransportAuthorizationException;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.schema.JsonSchemaValidator;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpTransportException;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.tls.TlsConfiguration;
import io.quarkus.tls.TlsConfigurationRegistry;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;

import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Lists the tools of a live MCP server, over the Streamable HTTP transport of the official MCP
 * Java SDK.
 * <p>
 * Follows the MCP 2026-07-28 Streamable HTTP backward-compatibility rule: tries a modern
 * (stateless, no {@code initialize}) request first unless the endpoint (scheme, host, port and
 * path) is cached as legacy, falls back to the legacy {@code initialize} handshake on HTTP
 * 400/404/405 without a recognized modern JSON-RPC error, and re-probes if a cached era
 * assumption later fails. The era is cached per endpoint rather than per origin, so a legacy and
 * a modern endpoint served from one origin (for example {@code /mcp} and {@code /mcp-modern}) do
 * not evict each other's entry.
 * <p>
 * Redirects are never followed, every request has a timeout and the whole listing a deadline,
 * every message and the listed tools as a whole have a size bound, and the number of tools and
 * pages is bounded. HTTPS connections trust the JVM's default truststore, or the TLS configuration
 * named by {@code apicurio.mcp-import.tls-configuration.name}. Headers from the request are added to every call
 * to the server and nowhere else.
 */
@ApplicationScoped
public class McpToolsClient {

    private static final Logger log = LoggerFactory.getLogger(McpToolsClient.class);

    static final int MAX_CACHED_ENDPOINTS = 1024;

    private static final McpSchema.Implementation CLIENT_INFO = new McpSchema.Implementation(
            "apicurio-registry-mcp-import", "1.0.0");

    // The import lists tools and never calls them, so tool results are never validated.
    private static final JsonSchemaValidator NO_RESULT_VALIDATION = (schema, content) -> JsonSchemaValidator.ValidationResponse
            .asValid(null);

    // The HTTP transport reports a message over maxResponseSize (whole body, SSE line or SSE
    // event) as an McpTransportException with this phrase and no more specific type.
    // McpToolsClientTest pins it: an SDK change fails that test instead of turning oversize
    // responses into protocol errors.
    static final String SDK_MAX_SIZE_PHRASE = "exceeds the maximum allowed size";

    enum ProtocolEra {
        MODERN,
        LEGACY
    }

    private final JacksonMcpJsonMapper jsonMapper = new JacksonMcpJsonMapper();
    private final ModernMcpToolsClient modernClient = new ModernMcpToolsClient(jsonMapper);

    private final ReentrantLock eraCacheLock = new ReentrantLock();
    private final Map<String, ProtocolEra> eraByEndpoint = new LinkedHashMap<>(64, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, ProtocolEra> eldest) {
            return size() > MAX_CACHED_ENDPOINTS;
        }
    };

    @Inject
    McpImportConfig config;

    @Inject
    TlsConfigurationRegistry tlsRegistry;

    private volatile SSLContext sslContext;

    /**
     * The handshake result and every tool the server lists, in order.
     */
    public record ServerTools(McpSchema.Implementation serverInfo, List<McpSchema.Tool> tools) {
    }

    /**
     * @param uri a URL already allowed by {@link McpImportTargetPolicy}
     * @throws McpImportException if the server cannot be reached or its answer cannot be used
     */
    public ServerTools listTools(URI uri, Map<String, String> headers) {
        return listTools(uri, headers, new Limits(Duration.ofSeconds(config.getTimeoutSeconds()),
                Duration.ofSeconds(config.getTotalTimeoutSeconds()), config.getResponseMaxSize(),
                config.getToolsMaxSize(), config.getToolsMaxTotalSize()), sslContext);
    }

    /**
     * Resolves the TLS configuration at startup, so a name that does not exist stops the registry
     * instead of failing each import.
     */
    void resolveTls(@Observes StartupEvent event) {
        sslContext = sslContext(tlsRegistry, config.getTlsConfigurationName().orElse(null));
    }

    /**
     * @return the SSL context of the named TLS configuration, or null for the JVM default
     * @throws IllegalStateException if no TLS configuration has this name
     */
    static SSLContext sslContext(TlsConfigurationRegistry registry, String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        TlsConfiguration tls = registry.get(name).orElseThrow(() -> new IllegalStateException(
                "apicurio.mcp-import.tls-configuration.name is '" + name
                        + "', but no TLS configuration has that name (quarkus.tls." + name + ".*)"));
        try {
            return tls.createSSLContext();
        } catch (Exception e) {
            throw new IllegalStateException("The TLS configuration '" + name + "' cannot be used for MCP imports", e);
        }
    }

    /**
     * @param timeout for connecting and for each request
     * @param totalTimeout for the whole listing, checked between requests
     * @param maxMessageSize of each message from the server
     * @param maxTools listed in total
     * @param maxTotalSize of the listed tool definitions, serialized as JSON
     */
    record Limits(Duration timeout, Duration totalTimeout, int maxMessageSize, int maxTools, long maxTotalSize) {
    }

    ServerTools listTools(URI uri, Map<String, String> headers, Limits limits) {
        return listTools(uri, headers, limits, null);
    }

    /**
     * @param ssl for HTTPS connections, or null for the JVM default
     */
    ServerTools listTools(URI uri, Map<String, String> headers, Limits limits, SSLContext ssl) {
        long deadline = System.nanoTime() + limits.totalTimeout().toNanos();
        Map<String, String> outbound = headers == null ? Map.of() : Map.copyOf(headers);
        String endpointKey = endpointKey(uri);
        ProtocolEra cached = cachedEra(endpointKey);

        if (cached == ProtocolEra.LEGACY) {
            return listWithCachedLegacy(uri, outbound, limits, ssl, deadline, endpointKey);
        }
        return listModernFirst(uri, outbound, limits, ssl, deadline, endpointKey);
    }

    private ServerTools listModernFirst(URI uri, Map<String, String> outbound, Limits limits, SSLContext ssl,
            long deadline, String endpointKey) {
        try {
            ServerTools tools = modernClient.listTools(uri, outbound, limits, ssl, deadline);
            rememberEra(endpointKey, ProtocolEra.MODERN);
            return tools;
        } catch (ModernMcpToolsClient.FallbackSignal fallback) {
            requireTimeLeft(deadline);
            try {
                ServerTools tools = listToolsLegacy(uri, outbound, limits, ssl, deadline);
                rememberEra(endpointKey, ProtocolEra.LEGACY);
                return tools;
            } catch (LegacyInitializeFailure initFailure) {
                forgetEra(endpointKey);
                throw translate(initFailure.getCause());
            } catch (McpImportException e) {
                forgetEra(endpointKey);
                throw e;
            } catch (RuntimeException e) {
                forgetEra(endpointKey);
                throw translate(e);
            }
        }
    }

    private ServerTools listWithCachedLegacy(URI uri, Map<String, String> outbound, Limits limits, SSLContext ssl,
            long deadline, String endpointKey) {
        try {
            return listToolsLegacy(uri, outbound, limits, ssl, deadline);
        } catch (LegacyInitializeFailure initFailure) {
            forgetEra(endpointKey);
            if (!shouldReprobeModern(initFailure.getCause())) {
                throw translate(initFailure.getCause());
            }
            requireTimeLeft(deadline);
            try {
                ServerTools tools = modernClient.listTools(uri, outbound, limits, ssl, deadline);
                rememberEra(endpointKey, ProtocolEra.MODERN);
                return tools;
            } catch (ModernMcpToolsClient.FallbackSignal notModern) {
                throw translate(initFailure.getCause());
            }
        } catch (McpImportException e) {
            throw e;
        } catch (RuntimeException e) {
            throw translate(e);
        }
    }

    private ServerTools listToolsLegacy(URI uri, Map<String, String> outbound, Limits limits, SSLContext ssl,
            long deadline) {
        Duration timeout = limits.timeout();
        int maxMessageSize = limits.maxMessageSize();
        int maxTools = limits.maxTools();
        HttpClient.Builder httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER);
        if (ssl != null) {
            httpClient.sslContext(ssl);
        }
        HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport
                .builder(baseUri(uri))
                .endpoint(endpoint(uri))
                .clientBuilder(httpClient)
                .connectTimeout(timeout)
                .maxResponseSize(maxMessageSize)
                .jsonMapper(jsonMapper)
                .httpRequestCustomizer((builder, method, endpoint, body, context) -> outbound.forEach(builder::header))
                .build();

        McpSyncClient client = McpClient.sync(transport)
                .clientInfo(CLIENT_INFO)
                .requestTimeout(timeout)
                .initializationTimeout(timeout)
                .jsonSchemaValidator(NO_RESULT_VALIDATION)
                .build();
        try {
            McpSchema.InitializeResult init;
            try {
                init = client.initialize();
            } catch (RuntimeException e) {
                throw new LegacyInitializeFailure(e);
            }
            List<McpSchema.Tool> tools = new ArrayList<>();
            Set<String> seenCursors = new HashSet<>();
            String cursor = null;
            long totalSize = 0L;
            do {
                requireTimeLeft(deadline);
                McpSchema.ListToolsResult page = client.listTools(cursor);
                if (page.tools() != null) {
                    totalSize += serializedSize(jsonMapper, page.tools());
                    if (totalSize > limits.maxTotalSize()) {
                        throw new McpImportException(Reason.OVERSIZE,
                                "The tools listed by the MCP server are larger in total than this registry accepts.");
                    }
                    tools.addAll(page.tools());
                }
                if (tools.size() > maxTools) {
                    throw new McpImportException(Reason.TOO_MANY_TOOLS,
                            "The MCP server lists more tools than this registry imports (" + maxTools + ").");
                }
                cursor = page.nextCursor();
                // A server repeating a cursor would page forever; one that pages without tools too.
                if (cursor != null && (!seenCursors.add(cursor) || page.tools() == null || page.tools().isEmpty())) {
                    throw new McpImportException(Reason.PROTOCOL,
                            "The MCP server's tool list does not end.");
                }
            } while (cursor != null);
            return new ServerTools(init.serverInfo(), tools);
        } catch (LegacyInitializeFailure | McpImportException e) {
            throw e;
        } catch (RuntimeException e) {
            throw translate(e);
        } finally {
            closeQuietly(client);
        }
    }

    private static boolean shouldReprobeModern(Throwable error) {
        boolean sawRejection = false;
        Set<Throwable> seen = new HashSet<>();
        for (Throwable t = error; t != null && seen.add(t); t = t.getCause()) {
            if (t instanceof TimeoutException || t instanceof HttpTimeoutException
                    || t instanceof ConnectException || t instanceof UnknownHostException
                    || t instanceof SSLException
                    || t instanceof McpHttpClientTransportAuthorizationException) {
                return false;
            }
            if (t instanceof McpTransportException && t.getMessage() != null
                    && t.getMessage().contains(SDK_MAX_SIZE_PHRASE)) {
                return false;
            }
            if (t instanceof McpError || t instanceof McpTransportException) {
                sawRejection = true;
            }
        }
        return sawRejection;
    }

    static void requireTimeLeft(long deadline) {
        if (System.nanoTime() - deadline > 0L) {
            throw new McpImportException(Reason.TIMEOUT, "The MCP server did not list its tools in time.");
        }
    }

    static long serializedSize(McpJsonMapper mapper, List<McpSchema.Tool> tools) {
        try {
            return mapper.writeValueAsString(tools).getBytes(StandardCharsets.UTF_8).length;
        } catch (Exception e) {
            throw new McpImportException(Reason.PROTOCOL, "A tool listed by the MCP server could not be read.");
        }
    }

    static McpImportException translate(Throwable e) {
        if (log.isDebugEnabled()) {
            log.debug("MCP import could not list tools: {}", causeTypes(e));
        }
        Set<Throwable> seen = new HashSet<>();
        for (Throwable t = e; t != null && seen.add(t); t = t.getCause()) {
            if (t instanceof McpTransportException && t.getMessage() != null
                    && t.getMessage().contains(SDK_MAX_SIZE_PHRASE)) {
                return new McpImportException(Reason.OVERSIZE,
                        "A message from the MCP server is larger than this registry accepts.");
            }
            if (t instanceof TimeoutException || t instanceof HttpTimeoutException) {
                return new McpImportException(Reason.TIMEOUT, "The MCP server did not respond in time.");
            }
        }
        return new McpImportException(Reason.PROTOCOL,
                "The MCP server could not be reached, or did not answer as an MCP server over Streamable HTTP.");
    }

    ProtocolEra cachedEra(String endpointKey) {
        eraCacheLock.lock();
        try {
            return eraByEndpoint.get(endpointKey);
        } finally {
            eraCacheLock.unlock();
        }
    }

    void rememberEra(String endpointKey, ProtocolEra era) {
        eraCacheLock.lock();
        try {
            eraByEndpoint.put(endpointKey, era);
        } finally {
            eraCacheLock.unlock();
        }
    }

    void forgetEra(String endpointKey) {
        eraCacheLock.lock();
        try {
            eraByEndpoint.remove(endpointKey);
        } finally {
            eraCacheLock.unlock();
        }
    }

    int cachedEndpointCount() {
        eraCacheLock.lock();
        try {
            return eraByEndpoint.size();
        } finally {
            eraCacheLock.unlock();
        }
    }

    /**
     * The era cache key: scheme, host, port (defaulted per scheme) and path. The query is left
     * out, it does not select a different server implementation.
     */
    static String endpointKey(URI uri) {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        int port = uri.getPort();
        if (port < 0) {
            if ("https".equals(scheme)) {
                port = 443;
            } else if ("http".equals(scheme)) {
                port = 80;
            }
        }
        String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
        return scheme + "://" + host + ":" + port + path;
    }

    private static final class LegacyInitializeFailure extends RuntimeException {

        private static final long serialVersionUID = 1L;

        LegacyInitializeFailure(Throwable cause) {
            super(cause);
        }
    }

    /**
     * The exception types along the cause chain. Messages are left out: an exception raised while
     * sending a request can repeat a header value, and one raised while reading can repeat what
     * the server sent.
     */
    static String causeTypes(Throwable e) {
        StringBuilder types = new StringBuilder();
        Set<Throwable> seen = new HashSet<>();
        for (Throwable t = e; t != null && seen.add(t); t = t.getCause()) {
            if (!types.isEmpty()) {
                types.append(" <- ");
            }
            types.append(t.getClass().getName());
        }
        return types.toString();
    }

    private static void closeQuietly(McpSyncClient client) {
        try {
            client.closeGracefully();
        } catch (RuntimeException e) {
            if (log.isDebugEnabled()) {
                log.debug("Closing the MCP import client failed: {}", causeTypes(e));
            }
        }
    }

    private static String baseUri(URI uri) {
        return uri.getScheme() + "://" + uri.getRawAuthority();
    }

    private static String endpoint(URI uri) {
        String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
        return uri.getRawQuery() == null ? path : path + "?" + uri.getRawQuery();
    }
}
