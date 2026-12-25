package io.apicurio.registry.agents.mcpimport;

import io.apicurio.registry.agents.mcpimport.McpImportException.Reason;
import io.apicurio.registry.agents.mcpimport.McpToolsClient.Limits;
import io.apicurio.registry.agents.mcpimport.McpToolsClient.ServerTools;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.modern.JsonRpc;
import io.modelcontextprotocol.modern.McpException;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.McpTimeoutException;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;
import io.modelcontextprotocol.modern.client.transport.McpHttpStatusException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.SSLContext;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Package-private adapter around the MCP Java SDK's modern (2026-07-28, stateless) client API.
 * Isolates {@code io.modelcontextprotocol.modern.*} imports from the rest of the codebase so any
 * SDK API changes before 3.0 stay contained here.
 */
final class ModernMcpToolsClient {

    private static final Logger log = LoggerFactory.getLogger(ModernMcpToolsClient.class);

    private static final McpSchema.Implementation CLIENT_INFO = McpSchema.Implementation
            .builder("apicurio-registry-mcp-import", "1.0.0").build();

    // Protocol versions are dates like "2026-07-28"; restrict reported values to short ASCII tokens
    // so an untrusted server cannot inject arbitrary text into error messages.
    private static final Pattern SAFE_VERSION = Pattern.compile("[A-Za-z0-9._-]{1,32}");
    private static final int MAX_REPORTED_VERSIONS = 8;

    private final McpJsonMapper jsonMapper;

    ModernMcpToolsClient(McpJsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    /**
     * Signals that the target rejected the initial modern request in a way that indicates a legacy
     * (initialize-based) MCP server rather than a modern MCP error.
     */
    static final class FallbackSignal extends RuntimeException {

        private static final long serialVersionUID = 1L;

        FallbackSignal(Throwable cause) {
            super(cause);
        }
    }

    ServerTools listTools(URI uri, Map<String, String> outbound, Limits limits, SSLContext ssl, long deadline) {
        Duration timeout = limits.timeout();
        HttpClient.Builder httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER);
        if (ssl != null) {
            httpClient.sslContext(ssl);
        }
        HttpClientMcpTransport.Builder transportBuilder = HttpClientMcpTransport.builder(uri)
                .clientBuilder(httpClient)
                .connectTimeout(timeout)
                .maxResponseSize(limits.maxMessageSize())
                .jsonMapper(jsonMapper);
        if (!outbound.isEmpty()) {
            transportBuilder.requestCustomizer(McpHttpRequestCustomizer.fromSync(
                    (request, reqHeaders, context) -> outbound.forEach(reqHeaders::add)));
        }
        // TODO: release the transport's HttpClient explicitly once the SDK allows it. In MCP Java
        // SDK 2.2.0 the modern McpSyncClient and HttpClientMcpTransport expose no close/shutdown
        // method and the transport builds its own HttpClient from our builder, so we cannot close
        // it; the client and its selector thread are reclaimed once unreachable after this call.
        McpSyncClient client = McpClient.sync(transportBuilder.build())
                .clientInfo(CLIENT_INFO)
                .jsonMapper(jsonMapper)
                .roundTimeout(timeout)
                .callTimeout(timeout)
                .build();

        List<io.modelcontextprotocol.spec.McpSchema.Tool> tools = new ArrayList<>();
        Set<String> seenCursors = new HashSet<>();
        String cursor = null;
        long totalSize = 0L;
        io.modelcontextprotocol.spec.McpSchema.Implementation serverInfo = null;
        boolean firstPage = true;
        do {
            McpToolsClient.requireTimeLeft(deadline);
            McpSchema.ListToolsResult page;
            try {
                McpSyncClient.ListSpec<McpSchema.ListToolsResult> spec = client.tools();
                if (cursor != null) {
                    spec = spec.cursor(cursor);
                }
                page = spec.list();
            } catch (RuntimeException e) {
                if (firstPage && isLegacyFallback(e)) {
                    throw new FallbackSignal(e);
                }
                throw translate(e);
            }
            firstPage = false;

            if (serverInfo == null) {
                serverInfo = extractServerInfo(page.meta());
            }
            List<io.modelcontextprotocol.spec.McpSchema.Tool> pageTools = toLegacyTools(page.tools());
            if (!pageTools.isEmpty()) {
                totalSize += McpToolsClient.serializedSize(jsonMapper, pageTools);
                if (totalSize > limits.maxTotalSize()) {
                    throw new McpImportException(Reason.OVERSIZE,
                            "The tools listed by the MCP server are larger in total than this registry accepts.");
                }
                tools.addAll(pageTools);
            }
            if (tools.size() > limits.maxTools()) {
                throw new McpImportException(Reason.TOO_MANY_TOOLS,
                        "The MCP server lists more tools than this registry imports (" + limits.maxTools() + ").");
            }
            cursor = page.nextCursor();
            // A server repeating a cursor would page forever; one that pages without tools too.
            if (cursor != null && (!seenCursors.add(cursor) || pageTools.isEmpty())) {
                throw new McpImportException(Reason.PROTOCOL,
                        "The MCP server's tool list does not end.");
            }
        } while (cursor != null);

        if (serverInfo == null) {
            serverInfo = discoverServerInfo(client, deadline);
        }
        return new ServerTools(serverInfo, tools);
    }

    /**
     * Per MCP 2026-07-28 Streamable HTTP backward-compatibility rules, HTTP 400/404/405 without a
     * recognized modern JSON-RPC error (or a non-modern JSON-RPC error such as "not initialized"
     * on the first request) indicates a legacy server. Only the errors the specification lists as
     * modern signals (unsupported protocol version, missing client capability, header mismatch,
     * method not found) identify a modern server and suppress legacy fallback. Generic JSON-RPC
     * errors such as internal error (-32603) or parse error (-32700) are what a legacy server
     * answers to a session-less request too, so they do not.
     */
    private boolean isLegacyFallback(Throwable error) {
        Set<Throwable> seen = new HashSet<>();
        for (Throwable t = error; t != null && seen.add(t); t = t.getCause()) {
            if (t instanceof McpTimeoutException) {
                return false;
            }
            if (t instanceof McpException mcp) {
                return !isRecognizedModernError(mcp.error());
            }
            if (t instanceof McpHttpStatusException status) {
                int code = status.statusCode();
                if (code != 400 && code != 404 && code != 405) {
                    return false;
                }
                return !containsRecognizedModernError(status.body());
            }
        }
        return false;
    }

    private boolean containsRecognizedModernError(String body) {
        return isRecognizedModernError(parseJsonRpcError(body));
    }

    private JsonRpc.JSONRPCResponse.JSONRPCError parseJsonRpcError(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            JsonRpc.JSONRPCMessage parsed = JsonRpc.deserializeMessage(jsonMapper, body);
            if (parsed instanceof JsonRpc.JSONRPCResponse response) {
                return response.error();
            }
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
        return null;
    }

    private static boolean isRecognizedModernError(JsonRpc.JSONRPCResponse.JSONRPCError error) {
        if (error == null || error.code() == null) {
            return false;
        }
        int code = error.code();
        return code == McpSchema.ErrorCodes.UNSUPPORTED_PROTOCOL_VERSION
                || code == McpSchema.ErrorCodes.MISSING_REQUIRED_CLIENT_CAPABILITY
                || code == McpSchema.ErrorCodes.HEADER_MISMATCH
                || code == McpSchema.ErrorCodes.METHOD_NOT_FOUND;
    }

    McpImportException translate(Throwable error) {
        Set<Throwable> seen = new HashSet<>();
        for (Throwable t = error; t != null && seen.add(t); t = t.getCause()) {
            if (t instanceof McpTimeoutException) {
                if (log.isDebugEnabled()) {
                    log.debug("Modern MCP import timed out: {}", McpToolsClient.causeTypes(error));
                }
                return new McpImportException(Reason.TIMEOUT, "The MCP server did not respond in time.");
            }
            if (t instanceof McpException mcp && isUnsupportedVersion(mcp.error())) {
                return new McpImportException(Reason.PROTOCOL, unsupportedVersionMessage(mcp.error()));
            }
            if (t instanceof McpHttpStatusException status) {
                JsonRpc.JSONRPCResponse.JSONRPCError parsed = parseJsonRpcError(status.body());
                if (isUnsupportedVersion(parsed)) {
                    return new McpImportException(Reason.PROTOCOL, unsupportedVersionMessage(parsed));
                }
            }
        }
        return McpToolsClient.translate(error);
    }

    private static boolean isUnsupportedVersion(JsonRpc.JSONRPCResponse.JSONRPCError error) {
        return error != null && Integer.valueOf(McpSchema.ErrorCodes.UNSUPPORTED_PROTOCOL_VERSION).equals(error.code());
    }

    private String unsupportedVersionMessage(JsonRpc.JSONRPCResponse.JSONRPCError error) {
        List<String> supported = supportedVersions(error);
        if (supported.isEmpty()) {
            return "The MCP server does not support protocol version " + McpSchema.LATEST_PROTOCOL_VERSION + ".";
        }
        return "The MCP server does not support protocol version " + McpSchema.LATEST_PROTOCOL_VERSION
                + " (server supports: " + String.join(", ", supported) + ").";
    }

    private List<String> supportedVersions(JsonRpc.JSONRPCResponse.JSONRPCError error) {
        if (error.data() == null) {
            return List.of();
        }
        try {
            McpSchema.UnsupportedProtocolVersionData data = jsonMapper.convertValue(error.data(),
                    McpSchema.UnsupportedProtocolVersionData.class);
            if (data == null || data.supported() == null) {
                return List.of();
            }
            return data.supported().stream()
                    .filter(v -> v != null && SAFE_VERSION.matcher(v).matches())
                    .distinct()
                    .limit(MAX_REPORTED_VERSIONS)
                    .toList();
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private io.modelcontextprotocol.spec.McpSchema.Implementation discoverServerInfo(McpSyncClient client,
            long deadline) {
        if (System.nanoTime() - deadline > 0L) {
            return null;
        }
        try {
            McpSchema.DiscoverResult discovered = client.discover();
            return discovered == null ? null : extractServerInfo(discovered.meta());
        } catch (RuntimeException e) {
            if (log.isDebugEnabled()) {
                log.debug("Modern MCP server/discover did not provide serverInfo: {}", McpToolsClient.causeTypes(e));
            }
            return null;
        }
    }

    private io.modelcontextprotocol.spec.McpSchema.Implementation extractServerInfo(Map<String, Object> meta) {
        if (meta == null) {
            return null;
        }
        Object raw = meta.get(McpSchema.MetaKeys.SERVER_INFO);
        if (raw == null) {
            return null;
        }
        try {
            McpSchema.Implementation modern = jsonMapper.convertValue(raw, McpSchema.Implementation.class);
            if (modern == null || modern.name() == null || modern.version() == null) {
                return null;
            }
            return new io.modelcontextprotocol.spec.McpSchema.Implementation(
                    modern.name(), modern.title(), modern.version(), modern.description(),
                    toLegacyIcons(modern.icons()), modern.websiteUrl());
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static List<io.modelcontextprotocol.spec.McpSchema.Tool> toLegacyTools(List<McpSchema.Tool> tools) {
        if (tools == null || tools.isEmpty()) {
            return List.of();
        }
        List<io.modelcontextprotocol.spec.McpSchema.Tool> result = new ArrayList<>(tools.size());
        for (McpSchema.Tool tool : tools) {
            result.add(new io.modelcontextprotocol.spec.McpSchema.Tool(
                    tool.name(), tool.title(), tool.description(), tool.inputSchema(), tool.outputSchema(),
                    toLegacyAnnotations(tool.annotations()), tool.meta(), toLegacyIcons(tool.icons())));
        }
        return result;
    }

    private static io.modelcontextprotocol.spec.McpSchema.ToolAnnotations toLegacyAnnotations(
            McpSchema.ToolAnnotations annotations) {
        if (annotations == null) {
            return null;
        }
        return new io.modelcontextprotocol.spec.McpSchema.ToolAnnotations(
                annotations.title(), annotations.readOnlyHint(), annotations.destructiveHint(),
                annotations.idempotentHint(), annotations.openWorldHint(), null);
    }

    private static List<io.modelcontextprotocol.spec.McpSchema.Icon> toLegacyIcons(List<McpSchema.Icon> icons) {
        if (icons == null) {
            return null;
        }
        List<io.modelcontextprotocol.spec.McpSchema.Icon> result = new ArrayList<>(icons.size());
        for (McpSchema.Icon icon : icons) {
            result.add(new io.modelcontextprotocol.spec.McpSchema.Icon(
                    icon.src(), icon.mimeType(), icon.sizes(), icon.theme()));
        }
        return result;
    }
}
