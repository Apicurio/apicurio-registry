package io.apicurio.registry.cli;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Help and the disabled feature for the agent commands. The base container leaves agent discovery
 * off, which is the default; {@link AgentDiscoveryCommandTest} covers the commands with it on.
 */
@QuarkusTest
class AgentCommandTest extends AbstractCLITest {

    @Test
    void help() {
        testHelpCommand("agent");
        testHelpCommand("agent", "get");
        testHelpCommand("agent", "catalog");
        testHelpCommand("search", "agent");
        testHelpCommand("search", "catalog");
    }

    @ParameterizedTest
    @CsvSource({
            "agent,               A2A support is disabled,        apicurio.a2a.enabled=true",
            "agent get x,         A2A support is disabled,        apicurio.a2a.enabled=true",
            "search agent,        A2A support is disabled,        apicurio.a2a.enabled=true",
            "agent catalog,       AI Catalog support is disabled, apicurio.ai-catalog.enabled=true",
            "search catalog text, ARD support is disabled,        apicurio.ard.enabled=true"
    })
    void disabledFeatureNamesTheSetting(String command, String reason, String setting) {
        int code = cmd.execute(command.split(" "));

        assertThat(code).as(withCliOutput("a disabled feature is a server error")).isEqualTo(3);
        assertThat(err.toString()).contains(reason).contains(setting);
    }
}
