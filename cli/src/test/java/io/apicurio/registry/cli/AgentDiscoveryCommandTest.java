package io.apicurio.registry.cli;

import com.fasterxml.jackson.databind.JsonNode;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import java.util.stream.StreamSupport;

import static io.apicurio.registry.cli.utils.Mapper.MAPPER;
import static java.time.Duration.ofSeconds;
import static java.util.Optional.ofNullable;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The agent commands against a Registry with agent discovery enabled.
 */
@QuarkusTest
class AgentDiscoveryCommandTest extends AbstractCLITest {

    private static final String TRANSLATOR = """
            {
              "name": "Translator",
              "description": "Translates text",
              "version": "2.1.0",
              "provider": {"organization": "Acme", "url": "https://acme.example.com"},
              "supportedInterfaces": [
                {"url": "https://translate.example.com/a2a", "protocolBinding": "jsonrpc", "protocolVersion": "1.0"}
              ],
              "capabilities": {"streaming": true, "pushNotifications": false},
              "skills": [
                {"id": "translate", "name": "Translate", "description": "Translates", "tags": ["text"]},
                {"id": "detect", "name": "Detect", "description": "Detects the language", "tags": ["text"]}
              ],
              "defaultInputModes": ["text", "audio"],
              "defaultOutputModes": ["text"]
            }""";
    private static final String SUMMARIZER = """
            {
              "name": "Summarizer",
              "description": "Summarizes text",
              "version": "1.0.0",
              "supportedInterfaces": [
                {"url": "https://summarize.example.com/a2a", "protocolBinding": "jsonrpc", "protocolVersion": "1.0"}
              ],
              "capabilities": {"streaming": false},
              "skills": [{"id": "summarize", "name": "Summarize", "description": "Summarizes", "tags": ["text"]}],
              "defaultInputModes": ["text"],
              "defaultOutputModes": ["text"]
            }""";

    private static String group;

    /** Replaces the container of {@link AbstractCLITest}, which does not have the agent features enabled. */
    @BeforeAll
    static void startRegistryWithAgents() {
        registryContainer.stop();
        var appImage = ofNullable(System.getProperty("test.app.image"))
                .orElse("quay.io/apicurio/apicurio-registry:latest-release");
        registryContainer = new GenericContainer<>(appImage)
                .withEnv("APICURIO_FEATURES_EXPERIMENTAL_ENABLED", "true")
                .withEnv("APICURIO_A2A_ENABLED", "true")
                .withEnv("APICURIO_AI_CATALOG_ENABLED", "true")
                .withEnv("APICURIO_ARD_ENABLED", "true")
                .withExposedPorts(8080)
                .waitingFor(Wait.forHttp("/apis/registry/v3/system/info")
                        .forStatusCode(200)
                        .withStartupTimeout(ofSeconds(60)));
        registryContainer.start();
        registryUrl = "http://localhost:" + registryContainer.getMappedPort(8080);
        group = null;
    }

    @BeforeEach
    void registerAgents() throws Exception {
        if (group == null) {
            var newGroup = "agents-" + UUID.randomUUID();
            create(newGroup, "translator", TRANSLATOR, "team=language");
            create(newGroup, "summarizer", SUMMARIZER, "team=docs");
            group = newGroup;
        }
        out.getBuffer().setLength(0);
    }

    private void create(String groupId, String artifactId, String card, String label) throws Exception {
        var file = Files.createTempFile("agent-card", ".json");
        try {
            Files.writeString(file, card);
            executeAndAssertSuccess("artifact", "create", artifactId, "-g", groupId, "--type", "AGENT_CARD",
                    "-l", label, "-f", file.toString());
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private JsonNode json(String... command) throws Exception {
        executeAndAssertSuccess(command);
        return MAPPER.readTree(out.toString());
    }

    private static List<String> values(JsonNode array, String field) {
        return StreamSupport.stream(array.spliterator(), false).map(item -> item.path(field).asText()).toList();
    }

    @Test
    void listsAgents() throws Exception {
        var results = json("agent", "-o", "json");

        assertThat(results.path("count").asInt()).isEqualTo(2);
        assertThat(values(results.path("agents"), "artifactId"))
                .containsExactlyInAnyOrder("translator", "summarizer");
    }

    @Test
    void listsAgentsAsTable() {
        executeAndAssertSuccess("agents");

        assertThat(out.toString()).contains("Artifact ID", "translator", "translate, detect", "summarizer");
    }

    @Test
    void pagesDoNotOverlap() throws Exception {
        var first = json("agent", "-s", "1", "-p", "1", "-o", "json");
        out.getBuffer().setLength(0);
        var second = json("agent", "-s", "1", "-p", "2", "-o", "json");

        assertThat(List.of(first.at("/agents/0/artifactId").asText(), second.at("/agents/0/artifactId").asText()))
                .containsExactlyInAnyOrder("translator", "summarizer");
    }

    @ParameterizedTest
    @CsvSource({
            "--name transl,                             translator",
            "--skill translate --skill detect,          translator",
            "--skill translate --skill summarize,       ",
            "--capability streaming,                    translator",
            "--capability streaming:false,              summarizer",
            "--input-mode audio,                        translator",
            "--output-mode text --skill summarize,      summarizer",
            "--output-mode image,                       ",
    })
    void searchFiltersAgents(String filters, String expected) throws Exception {
        var results = json(("search agent -o json " + filters).split(" "));

        assertThat(values(results.path("agents"), "artifactId"))
                .isEqualTo(expected == null ? List.of() : List.of(expected));
    }

    @Test
    void publicOnlyIsSentToTheServer() throws Exception {
        assertThat(json("search", "agent", "--public-only", "-o", "json").path("publicOnly").asBoolean()).isTrue();
    }

    @Test
    void getReturnsTheCardAsRegistered() {
        executeAndAssertSuccess("agent", "get", "translator", "-g", group, "-o", "json");

        assertThat(out.toString()).isEqualTo(TRANSLATOR + "\n");
    }

    @Test
    void getSummarizesTheCard() {
        executeAndAssertSuccess("agent", "get", "translator", "-g", group);

        assertThat(out.toString())
                .contains("Translator", "2.1.0", "Acme", "https://translate.example.com/a2a (jsonrpc)")
                .contains("translate, detect", "text, audio", "streaming")
                .doesNotContain("pushNotifications");
    }

    @Test
    void getReportsAMissingAgentOrVersion() {
        assertThat(cmd.execute("agent", "get", "missing", "-g", group)).isEqualTo(3);
        assertThat(err.toString()).contains("Error: Agent Card not found: " + group + "/missing");

        assertThat(cmd.execute("agent", "get", "translator", "-g", group, "--version", "99")).isEqualTo(3);
        assertThat(err.toString()).contains("Agent Card not found: " + group + "/translator");
    }

    @Test
    void catalogListsTheAgents() throws Exception {
        var catalog = json("agent", "catalog", "-o", "json");
        out.getBuffer().setLength(0);
        executeAndAssertSuccess("agent", "catalog");

        assertThat(values(catalog.path("entries"), "displayName")).contains("Translator", "Summarizer");
        assertThat(out.toString()).contains("Identifier", "Translator", "application/a2a-agent-card+json");
    }

    @Test
    void searchesTheCatalog() throws Exception {
        assertThat(values(json("search", "catalog", "transl", "-o", "json").path("results"), "displayName"))
                .containsExactly("Translator");
    }

    @ParameterizedTest
    @CsvSource({
            "--type a2a-agent-card,             2",
            "--type mcp-server-card,            0",
            "--tag team=docs,                   1",
            "--tag team=docs --tag team=language, 2",
    })
    void filtersTheCatalog(String filters, int expected) throws Exception {
        // Both names contain "a".
        assertThat(json(("search catalog a -o json " + filters).split(" ")).path("results")).hasSize(expected);
    }

    @Test
    void catalogSearchFollowsThePageTokens() throws Exception {
        executeAndAssertSuccess("search", "catalog", "a", "-s", "1");
        assertThat(out.toString()).contains("More results are available. Use '--page 2' to see them.");

        out.getBuffer().setLength(0);
        var first = json("search", "catalog", "a", "-s", "1", "-o", "json");
        out.getBuffer().setLength(0);
        var second = json("search", "catalog", "a", "-s", "1", "-p", "2", "-o", "json");
        out.getBuffer().setLength(0);
        var third = json("search", "catalog", "a", "-s", "1", "-p", "3", "-o", "json");

        assertThat(List.of(first.at("/results/0/displayName").asText(), second.at("/results/0/displayName").asText()))
                .containsExactlyInAnyOrder("Translator", "Summarizer");
        assertThat(second.has("pageToken")).isFalse();
        assertThat(third.path("results")).isEmpty();
    }

    @Test
    void invalidFilterIsReported() {
        assertThat(cmd.execute("search", "catalog", "a", "--type", "nonsense")).isEqualTo(3);
        assertThat(err.toString()).contains("Unsupported ARD filter value for 'type': nonsense");
    }
}
