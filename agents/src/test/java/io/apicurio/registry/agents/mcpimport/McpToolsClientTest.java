package io.apicurio.registry.agents.mcpimport;

import io.apicurio.registry.agents.mcpimport.McpImportException.Reason;
import io.apicurio.registry.agents.mcpimport.McpToolsClient.ServerTools;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpToolsClientTest {

    // Generous: used by every test except the two below that specifically exercise a timeout.
    // A tight budget here made toolsLargerInTotalThanAllowedAreRefused, oversizeMessageIsRefusedByTheSdkBound
    // and others fail intermittently in CI with TIMEOUT instead of their actual expected reason, once a
    // loaded runner made a request (which does nothing slow on its own) take longer than the budget
    // (#11513).
    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    // Short, and used only where the test deliberately makes a request slow and checks that the client
    // times out because of it.
    private static final Duration SHORT_TIMEOUT = Duration.ofSeconds(2);

    private final McpToolsClient client = new McpToolsClient();
    private McpTestServer server;

    @BeforeEach
    void start() throws Exception {
        server = new McpTestServer();
    }

    @AfterEach
    void stop() {
        server.close();
    }

    private ServerTools list(Map<String, String> headers, int maxMessage, int maxTools) {
        return client.listTools(URI.create(server.url()), headers,
                new McpToolsClient.Limits(TIMEOUT, Duration.ofMinutes(1), maxMessage, maxTools, Long.MAX_VALUE));
    }

    /** Ten pages of one tool each. */
    private void tenPages() {
        for (int i = 0; i < 10; i++) {
            String cursor = i == 0 ? "" : "p" + i;
            server.pages.put(cursor, List.of(McpTestServer.tool("t" + i, "string")));
            if (i < 9) {
                server.nextCursors.put(cursor, "p" + (i + 1));
            }
        }
    }

    @Test
    void listingThatTakesLongerThanTheTotalTimeoutStops() {
        tenPages();
        // Each request is well within its own timeout, but ten of them are not within the total
        server.delayMillis = 200;
        McpImportException e = assertThrows(McpImportException.class, () -> client.listTools(
                URI.create(server.url()), Map.of(),
                new McpToolsClient.Limits(TIMEOUT, Duration.ofMillis(500), 65536, 100, Long.MAX_VALUE)));
        assertEquals(Reason.TIMEOUT, e.getReason());
        assertTrue(server.requests.get() < 10, () -> "requests: " + server.requests.get());
    }

    @Test
    void toolsLargerInTotalThanAllowedAreRefused() {
        tenPages();
        // Each page is small, but the ten together are not
        McpImportException e = assertThrows(McpImportException.class, () -> client.listTools(
                URI.create(server.url()), Map.of(), new McpToolsClient.Limits(TIMEOUT, Duration.ofMinutes(1),
                        65536, 100, 1000)));
        assertEquals(Reason.OVERSIZE, e.getReason());
        assertEquals(10, list(Map.of(), 65536, 100).tools().size());
    }

    private McpImportException failure(int maxMessage, int maxTools) {
        return assertThrows(McpImportException.class, () -> list(Map.of(), maxMessage, maxTools));
    }

    @Test
    void listsEveryPageAndSendsHeadersOnEveryRequest() {
        server.pages.put("", List.of(McpTestServer.tool("a", "string")));
        server.nextCursors.put("", "p2");
        server.pages.put("p2", List.of(McpTestServer.tool("b", "string"), McpTestServer.tool("c", "integer")));

        ServerTools tools = list(Map.of("Authorization", "Bearer secret-token"), 65536, 10);

        assertEquals("test-server", tools.serverInfo().name());
        assertEquals(List.of("a", "b", "c"), tools.tools().stream().map(t -> t.name()).toList());
        // initialize, notifications/initialized, two tools/list pages; each carried the header.
        assertTrue(server.receivedHeaders.size() >= 4, () -> "requests: " + server.receivedHeaders.size());
        assertTrue(server.receivedHeaders.stream()
                .allMatch(h -> "Bearer secret-token".equals(h.get("authorization"))));
    }

    @Test
    void keepsNumbersAsSent() {
        server.tools(new JsonObject().put("name", "precise").put("inputSchema", new JsonObject()
                .put("type", "object").put("properties", new JsonObject().put("x", new JsonObject()
                        .put("type", "number").put("maximum", new BigDecimal("9007199254740993.5"))))));

        ServerTools tools = list(Map.of(), 65536, 10);

        @SuppressWarnings("unchecked")
        Map<String, Object> x = (Map<String, Object>) ((Map<String, Object>) tools.tools().get(0).inputSchema()
                .get("properties")).get("x");
        assertEquals(new BigDecimal("9007199254740993.5"), x.get("maximum"));
    }

    @Test
    void doesNotFollowRedirects() throws Exception {
        try (McpTestServer target = new McpTestServer()) {
            target.tools(McpTestServer.tool("hidden", "string"));
            server.redirectTo = target.url();

            McpImportException e = failure(65536, 10);

            assertEquals(Reason.PROTOCOL, e.getReason());
            assertEquals(0, target.requests.get(), "the redirect target must never be contacted");
        }
    }

    @Test
    void slowServerTimesOut() {
        server.tools(McpTestServer.tool("a", "string"));
        server.delayMillis = 2500;

        McpImportException e = assertThrows(McpImportException.class, () -> client.listTools(
                URI.create(server.url()), Map.of(),
                new McpToolsClient.Limits(SHORT_TIMEOUT, Duration.ofMinutes(1), 65536, 10, Long.MAX_VALUE)));

        assertEquals(Reason.TIMEOUT, e.getReason());
        assertEquals("The MCP server did not respond in time.", e.getMessage());
    }

    @Test
    void oversizeMessageIsRefusedByTheSdkBound() {
        server.tools(McpTestServer.tool("a", "string"));
        server.paddingBytes = 20_000;

        McpImportException e = failure(10_000, 10);

        // Pins how the SDK reports a size violation; see McpToolsClient.SDK_MAX_SIZE_PHRASE.
        assertEquals(Reason.OVERSIZE, e.getReason());
    }

    @Test
    void tooManyToolsIsRefused() {
        server.tools(McpTestServer.tool("a", "string"), McpTestServer.tool("b", "string"),
                McpTestServer.tool("c", "string"));

        McpImportException e = failure(65536, 2);

        assertEquals(Reason.TOO_MANY_TOOLS, e.getReason());
        assertTrue(e.getMessage().contains("(2)"), e.getMessage());
    }

    @Test
    void repeatedCursorIsRefusedInsteadOfPagingForever() {
        server.pages.put("", List.of(McpTestServer.tool("a", "string")));
        server.nextCursors.put("", "again");
        server.pages.put("again", List.of(McpTestServer.tool("b", "string")));
        server.nextCursors.put("again", "again");

        McpImportException e = failure(65536, 100);

        assertEquals(Reason.PROTOCOL, e.getReason());
        assertEquals("The MCP server's tool list does not end.", e.getMessage());
    }

    @Test
    void unreachableServerIsAProtocolFailureWithoutDetails() {
        server.close();

        McpImportException e = failure(65536, 10);

        assertEquals(Reason.PROTOCOL, e.getReason());
        assertFalse(e.getMessage().contains("127.0.0.1"), e.getMessage());
        assertNull(e.getCause(), "the cause would reach the client through the REST error mapper");
    }

    @Test
    void modernOnlyListsEveryPageAndSendsHeadersWithoutInitialize() {
        server.mode = McpTestServer.Mode.MODERN_ONLY;
        server.pages.put("", List.of(McpTestServer.tool("a", "string")));
        server.nextCursors.put("", "p2");
        server.pages.put("p2", List.of(McpTestServer.tool("b", "string"), McpTestServer.tool("c", "integer")));

        ServerTools tools = list(Map.of("Authorization", "Bearer secret-token"), 65536, 10);

        assertEquals("test-server", tools.serverInfo().name());
        assertEquals("1.0.0", tools.serverInfo().version());
        assertEquals(List.of("a", "b", "c"), tools.tools().stream().map(t -> t.name()).toList());
        assertEquals(List.of("tools/list", "tools/list"), server.receivedMethods);
        assertEquals(2, server.receivedHeaders.size());
        assertTrue(server.receivedHeaders.stream()
                .allMatch(h -> "Bearer secret-token".equals(h.get("authorization"))));
        assertTrue(server.receivedHeaders.stream()
                .allMatch(h -> "2026-07-28".equals(h.get("mcp-protocol-version"))));
        assertTrue(server.receivedHeaders.stream()
                .allMatch(h -> "tools/list".equals(h.get("mcp-method"))));
    }

    @Test
    void modernOnlyFallsBackToServerDiscoverWhenToolsListOmitsServerInfo() {
        server.mode = McpTestServer.Mode.MODERN_ONLY;
        server.includeServerInfoInToolsList = false;
        server.tools(McpTestServer.tool("a", "string"));

        ServerTools tools = list(Map.of("Authorization", "Bearer secret-token"), 65536, 10);

        assertEquals("test-server", tools.serverInfo().name());
        assertEquals(List.of("a"), tools.tools().stream().map(t -> t.name()).toList());
        assertEquals(List.of("tools/list", "server/discover"), server.receivedMethods);
        assertTrue(server.receivedHeaders.stream()
                .allMatch(h -> "Bearer secret-token".equals(h.get("authorization"))));
    }

    @ParameterizedTest
    @ValueSource(ints = { 400, 404, 405 })
    void legacyOnlyFallsBackOnceAndCachesEndpointForSecondCall(int rejectionStatus) {
        server.mode = McpTestServer.Mode.LEGACY_ONLY;
        server.legacyRejectionStatus = rejectionStatus;
        server.tools(McpTestServer.tool("a", "string"));

        ServerTools first = list(Map.of(), 65536, 10);
        assertEquals(List.of("a"), first.tools().stream().map(t -> t.name()).toList());
        // First call probes modern tools/list (rejected with the status), then falls back to initialize.
        assertEquals("tools/list", server.receivedMethods.get(0));
        assertEquals("initialize", server.receivedMethods.get(1), () -> "methods: " + server.receivedMethods);
        assertTrue(server.receivedMethods.contains("initialize"), () -> "methods: " + server.receivedMethods);

        server.receivedMethods.clear();
        ServerTools second = list(Map.of(), 65536, 10);
        assertEquals(List.of("a"), second.tools().stream().map(t -> t.name()).toList());
        // Second call uses the cached legacy era directly without a wasted modern probe.
        assertEquals("initialize", server.receivedMethods.get(0), () -> "methods: " + server.receivedMethods);
    }

    @Test
    void legacyOnlyReturningLegacyJsonRpcErrorFallsBackToInitialize() {
        server.mode = McpTestServer.Mode.LEGACY_ONLY;
        server.legacyJsonRpcErrorOnModern = true;
        server.tools(McpTestServer.tool("a", "string"));

        ServerTools tools = list(Map.of(), 65536, 10);

        assertEquals("test-server", tools.serverInfo().name());
        assertEquals(List.of("a"), tools.tools().stream().map(t -> t.name()).toList());
        assertTrue(server.receivedMethods.contains("initialize"), () -> "methods: " + server.receivedMethods);
    }

    @ParameterizedTest
    @ValueSource(ints = { -32603, -32700 })
    void legacyOnlyAnsweringProbeWithGenericJsonRpcErrorFallsBackToInitialize(int errorCode) {
        // A legacy server may answer a session-less request with internal error or parse error;
        // neither is one of the errors that identify a modern server.
        server.mode = McpTestServer.Mode.LEGACY_ONLY;
        server.legacyJsonRpcErrorOnModern = true;
        server.legacyJsonRpcErrorCode = errorCode;
        server.tools(McpTestServer.tool("a", "string"));

        ServerTools tools = list(Map.of(), 65536, 10);

        assertEquals("test-server", tools.serverInfo().name());
        assertEquals(List.of("a"), tools.tools().stream().map(t -> t.name()).toList());
        assertEquals("tools/list", server.receivedMethods.get(0));
        assertEquals("initialize", server.receivedMethods.get(1), () -> "methods: " + server.receivedMethods);
    }

    @ParameterizedTest
    @ValueSource(ints = { 401, 403 })
    void authorizationFailureOnModernProbeDoesNotFallBack(int status) {
        server.mode = McpTestServer.Mode.LEGACY_ONLY;
        server.legacyRejectionStatus = status;
        server.tools(McpTestServer.tool("a", "string"));

        McpImportException e = failure(65536, 10);

        assertEquals(Reason.PROTOCOL, e.getReason());
        assertEquals("The MCP server could not be reached, or did not answer as an MCP server over Streamable HTTP.",
                e.getMessage());
        assertNull(e.getCause(), "the cause would reach the client through the REST error mapper");
        assertEquals(List.of("tools/list"), server.receivedMethods);
        assertEquals(1, server.requests.get());
    }

    @Test
    void legacyAndModernEndpointsOnOneOriginAreCachedSeparately() {
        String legacyUrl = server.url("/mcp");
        String modernUrl = server.url("/mcp-modern");
        server.modeByPath.put("/mcp", McpTestServer.Mode.LEGACY_ONLY);
        server.modeByPath.put("/mcp-modern", McpTestServer.Mode.MODERN_ONLY);
        server.tools(McpTestServer.tool("a", "string"));
        McpToolsClient.Limits limits = new McpToolsClient.Limits(TIMEOUT, Duration.ofMinutes(1), 65536, 10,
                Long.MAX_VALUE);

        // Learn the era of both endpoints.
        client.listTools(URI.create(legacyUrl), Map.of(), limits);
        client.listTools(URI.create(modernUrl), Map.of(), limits);
        assertEquals(McpToolsClient.ProtocolEra.LEGACY,
                client.cachedEra(McpToolsClient.endpointKey(URI.create(legacyUrl))));
        assertEquals(McpToolsClient.ProtocolEra.MODERN,
                client.cachedEra(McpToolsClient.endpointKey(URI.create(modernUrl))));

        // Alternating calls go straight to each endpoint's era: no wasted probe, no thrashing.
        server.receivedMethods.clear();
        client.listTools(URI.create(legacyUrl), Map.of(), limits);
        assertEquals("initialize", server.receivedMethods.get(0), () -> "methods: " + server.receivedMethods);
        server.receivedMethods.clear();
        client.listTools(URI.create(modernUrl), Map.of(), limits);
        assertEquals(List.of("tools/list"), server.receivedMethods);
        server.receivedMethods.clear();
        client.listTools(URI.create(legacyUrl), Map.of(), limits);
        assertEquals("initialize", server.receivedMethods.get(0), () -> "methods: " + server.receivedMethods);
        assertEquals(2, client.cachedEndpointCount());
    }

    @Test
    void endpointKeyIncludesPathAndDefaultsThePort() {
        assertEquals("http://host:80/mcp", McpToolsClient.endpointKey(URI.create("HTTP://Host/mcp")));
        assertEquals("https://host:443/", McpToolsClient.endpointKey(URI.create("https://host")));
        assertEquals("https://host:8443/mcp", McpToolsClient.endpointKey(URI.create("https://host:8443/mcp?x=1")));
        assertFalse(McpToolsClient.endpointKey(URI.create("http://host/mcp"))
                .equals(McpToolsClient.endpointKey(URI.create("http://host/mcp-modern"))));
    }

    @Test
    void dualEraServerStaysOnModernPathWithoutInitialize() {
        server.mode = McpTestServer.Mode.DUAL_ERA;
        server.tools(McpTestServer.tool("a", "string"), McpTestServer.tool("b", "integer"));

        ServerTools tools = list(Map.of(), 65536, 10);

        assertEquals("test-server", tools.serverInfo().name());
        assertEquals(List.of("a", "b"), tools.tools().stream().map(t -> t.name()).toList());
        assertFalse(server.receivedMethods.contains("initialize"), () -> "methods: " + server.receivedMethods);
        assertEquals(List.of("tools/list"), server.receivedMethods);
    }

    @Test
    void versionMismatchFailsClearlyWithoutFallingBack() {
        server.mode = McpTestServer.Mode.VERSION_MISMATCH;
        server.supportedVersions = List.of("2027-01-01", "2026-10-01", "<script>bad</script>");

        McpImportException e = failure(65536, 10);

        assertEquals(Reason.PROTOCOL, e.getReason());
        assertNull(e.getCause(), "the cause would reach the client through the REST error mapper");
        assertTrue(e.getMessage().contains("2026-07-28"), e.getMessage());
        assertTrue(e.getMessage().contains("2027-01-01, 2026-10-01"), e.getMessage());
        assertFalse(e.getMessage().contains("<script>"), e.getMessage());
        assertFalse(server.receivedMethods.contains("initialize"), () -> "methods: " + server.receivedMethods);
        assertEquals(1, server.requests.get());
    }

    @Test
    void cachedLegacyOriginReprobesWhenServerUpgradesToModern() {
        server.mode = McpTestServer.Mode.LEGACY_ONLY;
        server.tools(McpTestServer.tool("v1", "string"));
        assertEquals(List.of("v1"), list(Map.of(), 65536, 10).tools().stream().map(t -> t.name()).toList());

        // Server upgrades on the same origin to modern-only.
        server.mode = McpTestServer.Mode.MODERN_ONLY;
        server.tools(McpTestServer.tool("v2", "string"));
        server.receivedMethods.clear();

        ServerTools upgraded = list(Map.of(), 65536, 10);
        assertEquals("test-server", upgraded.serverInfo().name());
        assertEquals(List.of("v2"), upgraded.tools().stream().map(t -> t.name()).toList());

        // Subsequent call stays directly on modern without touching initialize.
        server.receivedMethods.clear();
        assertEquals(List.of("v2"), list(Map.of(), 65536, 10).tools().stream().map(t -> t.name()).toList());
        assertEquals(List.of("tools/list"), server.receivedMethods);
    }

    @Test
    void cachedModernOriginFallsBackWhenServerDowngradesToLegacy() {
        server.mode = McpTestServer.Mode.MODERN_ONLY;
        server.tools(McpTestServer.tool("v1", "string"));
        assertEquals(List.of("v1"), list(Map.of(), 65536, 10).tools().stream().map(t -> t.name()).toList());

        server.mode = McpTestServer.Mode.LEGACY_ONLY;
        server.tools(McpTestServer.tool("v2", "string"));
        server.receivedMethods.clear();

        ServerTools downgraded = list(Map.of(), 65536, 10);
        assertEquals(List.of("v2"), downgraded.tools().stream().map(t -> t.name()).toList());
        assertTrue(server.receivedMethods.contains("initialize"), () -> "methods: " + server.receivedMethods);
    }

    @Test
    void originCacheIsBounded() {
        int total = McpToolsClient.MAX_CACHED_ENDPOINTS + 50;
        for (int i = 0; i < total; i++) {
            client.rememberEra("http://host-" + i + ":80", McpToolsClient.ProtocolEra.MODERN);
        }
        assertEquals(McpToolsClient.MAX_CACHED_ENDPOINTS, client.cachedEndpointCount());
        assertNull(client.cachedEra("http://host-0:80"));
        assertEquals(McpToolsClient.ProtocolEra.MODERN, client.cachedEra("http://host-" + (total - 1) + ":80"));
    }

    @Test
    void modernKeepsNumbersAsSent() {
        server.mode = McpTestServer.Mode.MODERN_ONLY;
        server.tools(new JsonObject().put("name", "precise").put("inputSchema", new JsonObject()
                .put("type", "object").put("properties", new JsonObject().put("x", new JsonObject()
                        .put("type", "number").put("maximum", new BigDecimal("9007199254740993.5"))))));

        ServerTools tools = list(Map.of(), 65536, 10);

        @SuppressWarnings("unchecked")
        Map<String, Object> x = (Map<String, Object>) ((Map<String, Object>) tools.tools().get(0).inputSchema()
                .get("properties")).get("x");
        assertEquals(new BigDecimal("9007199254740993.5"), x.get("maximum"));
    }

    @Test
    void modernDoesNotFollowRedirects() throws Exception {
        server.mode = McpTestServer.Mode.MODERN_ONLY;
        try (McpTestServer target = new McpTestServer()) {
            target.mode = McpTestServer.Mode.MODERN_ONLY;
            target.tools(McpTestServer.tool("hidden", "string"));
            server.redirectTo = target.url();

            McpImportException e = failure(65536, 10);

            assertEquals(Reason.PROTOCOL, e.getReason());
            assertEquals(0, target.requests.get(), "the redirect target must never be contacted");
            assertEquals(1, server.requests.get(), "a 307 redirect must not trigger legacy fallback");
        }
    }

    @Test
    void modernSlowServerTimesOut() {
        server.mode = McpTestServer.Mode.MODERN_ONLY;
        server.tools(McpTestServer.tool("a", "string"));
        server.delayMillis = 3000;

        McpImportException e = assertThrows(McpImportException.class, () -> client.listTools(
                URI.create(server.url()), Map.of(),
                new McpToolsClient.Limits(SHORT_TIMEOUT, Duration.ofMinutes(1), 65536, 10, Long.MAX_VALUE)));

        assertEquals(Reason.TIMEOUT, e.getReason());
        assertEquals("The MCP server did not respond in time.", e.getMessage());
        assertFalse(server.receivedMethods.contains("initialize"));
    }

    @Test
    void modernListingThatTakesLongerThanTheTotalTimeoutStops() {
        server.mode = McpTestServer.Mode.MODERN_ONLY;
        tenPages();
        server.delayMillis = 200;

        McpImportException e = assertThrows(McpImportException.class, () -> client.listTools(
                URI.create(server.url()), Map.of(),
                new McpToolsClient.Limits(TIMEOUT, Duration.ofMillis(500), 65536, 100, Long.MAX_VALUE)));

        assertEquals(Reason.TIMEOUT, e.getReason());
        assertTrue(server.requests.get() < 10, () -> "requests: " + server.requests.get());
    }

    @Test
    void modernOversizeMessageIsRefusedByTheSdkBound() {
        server.mode = McpTestServer.Mode.MODERN_ONLY;
        server.tools(McpTestServer.tool("a", "string"));
        server.paddingBytes = 20_000;

        McpImportException e = failure(10_000, 10);

        assertEquals(Reason.OVERSIZE, e.getReason());
        assertFalse(server.receivedMethods.contains("initialize"));
    }

    @Test
    void modernToolsLargerInTotalThanAllowedAreRefused() {
        server.mode = McpTestServer.Mode.MODERN_ONLY;
        tenPages();

        McpImportException e = assertThrows(McpImportException.class, () -> client.listTools(
                URI.create(server.url()), Map.of(), new McpToolsClient.Limits(TIMEOUT, Duration.ofMinutes(1),
                        65536, 100, 1000)));

        assertEquals(Reason.OVERSIZE, e.getReason());
        assertEquals(10, list(Map.of(), 65536, 100).tools().size());
    }

    @Test
    void modernTooManyToolsIsRefused() {
        server.mode = McpTestServer.Mode.MODERN_ONLY;
        server.tools(McpTestServer.tool("a", "string"), McpTestServer.tool("b", "string"),
                McpTestServer.tool("c", "string"));

        McpImportException e = failure(65536, 2);

        assertEquals(Reason.TOO_MANY_TOOLS, e.getReason());
        assertTrue(e.getMessage().contains("(2)"), e.getMessage());
    }

    @Test
    void modernRepeatedCursorIsRefusedInsteadOfPagingForever() {
        server.mode = McpTestServer.Mode.MODERN_ONLY;
        server.pages.put("", List.of(McpTestServer.tool("a", "string")));
        server.nextCursors.put("", "again");
        server.pages.put("again", List.of(McpTestServer.tool("b", "string")));
        server.nextCursors.put("again", "again");

        McpImportException e = failure(65536, 100);

        assertEquals(Reason.PROTOCOL, e.getReason());
        assertEquals("The MCP server's tool list does not end.", e.getMessage());
    }
}
