package io.apicurio.registry.agents.noprofile.rest.a2a;

import io.apicurio.registry.AbstractResourceTestBase;
import io.apicurio.registry.agents.noprofile.rest.mcptools.McpToolsEnabledProfile;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.RestAssured;
import io.restassured.specification.RequestSpecification;
import org.eclipse.microprofile.config.ConfigProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Tests A2A well-known endpoints when experimental features and MCP tools are enabled while A2A
 * is disabled.
 */
@QuarkusTest
@TestProfile(McpToolsEnabledProfile.class)
public class A2AFeatureGateTest extends AbstractResourceTestBase {

    private String serverRootUrl;

    @BeforeEach
    public void setUp() {
        int port = ConfigProvider.getConfig().getValue("quarkus.http.test-port", Integer.class);
        serverRootUrl = "http://localhost:" + port;
    }

    private RequestSpecification givenAtRoot() {
        return RestAssured.given().baseUri(serverRootUrl);
    }

    @Test
    public void testAgentCardSchemaBlockedWhenA2ADisabledAndMcpEnabled() {
        givenAtRoot()
                .when()
                .get("/.well-known/schemas/agent-card/v1")
                .then()
                .statusCode(404);
    }

    @Test
    public void testMcpToolSchemaAvailableWhenA2ADisabledAndMcpEnabled() {
        givenAtRoot()
                .when()
                .get("/.well-known/schemas/mcp-tool/v1")
                .then()
                .statusCode(200);
    }
}
