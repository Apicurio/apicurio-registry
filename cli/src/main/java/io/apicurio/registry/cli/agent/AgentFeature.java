package io.apicurio.registry.cli.agent;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * The server features behind the agent discovery endpoints. All of them are off by default.
 */
@Getter
@RequiredArgsConstructor
public enum AgentFeature {

    A2A("A2A", "apicurio.a2a.enabled"),
    AI_CATALOG("AI Catalog", "apicurio.ai-catalog.enabled"),
    ARD("ARD", "apicurio.ard.enabled");

    private final String label;
    private final String setting;
}
