package io.apicurio.registry.agents.noprofile.rest.mcptools;

import io.quarkus.test.junit.QuarkusTestProfile;

import java.util.Map;

/**
 * Test profile that enables MCP tools support while keeping A2A disabled.
 */
public class McpToolsEnabledProfile implements QuarkusTestProfile {

    @Override
    public Map<String, String> getConfigOverrides() {
        return Map.of(
                "apicurio.features.experimental.enabled", "true",
                "apicurio.a2a.enabled", "false",
                "apicurio.mcp-tools.enabled", "true"
        );
    }
}
