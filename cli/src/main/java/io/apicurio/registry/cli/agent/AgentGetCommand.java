package io.apicurio.registry.cli.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import io.apicurio.registry.cli.common.AbstractCommand;
import io.apicurio.registry.cli.common.CliException;
import io.apicurio.registry.cli.common.IdUtil;
import io.apicurio.registry.cli.common.OutputTypeMixin;
import io.apicurio.registry.cli.utils.OutputBuffer;
import io.apicurio.registry.cli.utils.TableBuilder;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import static io.apicurio.registry.cli.common.CliException.APPLICATION_ERROR_RETURN_CODE;
import static io.apicurio.registry.cli.common.IdUtil.displayGroupId;
import static io.apicurio.registry.cli.utils.Columns.ARTIFACT_ID;
import static io.apicurio.registry.cli.utils.Columns.CAPABILITIES;
import static io.apicurio.registry.cli.utils.Columns.DESCRIPTION;
import static io.apicurio.registry.cli.utils.Columns.FIELD;
import static io.apicurio.registry.cli.utils.Columns.GROUP_ID;
import static io.apicurio.registry.cli.utils.Columns.INPUT_MODES;
import static io.apicurio.registry.cli.utils.Columns.INTERFACES;
import static io.apicurio.registry.cli.utils.Columns.NAME;
import static io.apicurio.registry.cli.utils.Columns.OUTPUT_MODES;
import static io.apicurio.registry.cli.utils.Columns.PROVIDER;
import static io.apicurio.registry.cli.utils.Columns.SKILLS;
import static io.apicurio.registry.cli.utils.Columns.VALUE;
import static io.apicurio.registry.cli.utils.Columns.VERSION;
import static io.apicurio.registry.cli.utils.Mapper.MAPPER;
import static io.apicurio.registry.cli.utils.Utils.isBlank;

/**
 * Shows the Agent Card of one registered agent: a summary as a table, or the card itself as JSON.
 */
@Command(
        name = "get",
        description = "Get the Agent Card of a registered agent"
)
public class AgentGetCommand extends AbstractCommand {

    @Parameters(
            index = "0",
            description = "The artifact ID of the agent."
    )
    private String artifactId;

    @Option(
            names = {"-g", "--group"},
            description = "Group ID. If not provided, uses the groupId from the current context, or 'default'."
    )
    private String groupId;

    @Option(
            names = {"--version"},
            description = "Version expression (e.g. '1.0.0', 'branch=latest'). Defaults to the latest version."
    )
    private String version;

    @Mixin
    private OutputTypeMixin outputType;

    @Override
    public void run(final OutputBuffer output) throws Exception {
        final var resolvedGroupId = IdUtil.resolveGroupId(groupId, config);
        final var card = fetchCard(resolvedGroupId);
        switch (outputType.getOutputType()) {
            // The card exactly as it was registered, so it can be saved and used as a file.
            case json -> output.writeStdOutChunk(out -> {
                out.append(card);
                if (!card.endsWith("\n")) {
                    out.append('\n');
                }
            });
            case table -> printSummary(output, resolvedGroupId, parse(card));
        }
        IdUtil.updateArtifactContext(resolvedGroupId, artifactId, config, output);
    }

    private String fetchCard(final String resolvedGroupId) {
        final var registryClient = client.getRegistryClient();
        try (final var card = AgentUtil.discover(AgentFeature.A2A, () -> registryClient.wellKnown().agents()
                .byGroupId(resolvedGroupId).byArtifactId(artifactId).get(r -> {
                    if (!isBlank(version)) {
                        //noinspection ConstantConditions
                        r.queryParameters.version = version;
                    }
                }))) {
            return new String(card.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new CliException("Could not read the Agent Card.", ex, APPLICATION_ERROR_RETURN_CODE);
        }
    }

    private static JsonNode parse(final String card) {
        try {
            return MAPPER.readTree(card);
        } catch (JsonProcessingException ex) {
            // Registry only checks the content when a validity rule is configured.
            throw new CliException("The Agent Card is not valid JSON. Use '-o json' to see its content.",
                    APPLICATION_ERROR_RETURN_CODE);
        }
    }

    private void printSummary(final OutputBuffer output, final String resolvedGroupId, final JsonNode card) {
        output.writeStdOutChunk(out -> {
            final var table = new TableBuilder();
            table.addColumns(FIELD, VALUE);
            table.addRow(GROUP_ID, displayGroupId(resolvedGroupId));
            table.addRow(ARTIFACT_ID, artifactId);
            table.addRow(NAME, card.path("name").asText());
            table.addRow(DESCRIPTION, card.path("description").asText());
            table.addRow(VERSION, card.path("version").asText());
            table.addRow(PROVIDER, card.path("provider").path("organization").asText());
            table.addRow(INTERFACES, join(card.path("supportedInterfaces"), i -> i.path("url").asText()
                    + " (" + i.path("protocolBinding").asText() + ")"));
            table.addRow(SKILLS, join(card.path("skills"), skill -> skill.path("id").asText()));
            table.addRow(CAPABILITIES, card.path("capabilities").properties().stream()
                    .filter(capability -> capability.getValue().asBoolean())
                    .map(Map.Entry::getKey)
                    .collect(Collectors.joining(", ")));
            table.addRow(INPUT_MODES, join(card.path("defaultInputModes"), JsonNode::asText));
            table.addRow(OUTPUT_MODES, join(card.path("defaultOutputModes"), JsonNode::asText));
            table.print(out);
        });
    }

    private static String join(final JsonNode array, final Function<JsonNode, String> toText) {
        return StreamSupport.stream(array.spliterator(), false).map(toText).collect(Collectors.joining(", "));
    }
}
