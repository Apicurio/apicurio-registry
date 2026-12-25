package io.apicurio.registry.cli.search;

import io.apicurio.registry.cli.agent.AgentFeature;
import io.apicurio.registry.cli.agent.AgentUtil;
import io.apicurio.registry.cli.common.AbstractCommand;
import io.apicurio.registry.cli.common.ColumnsMixin;
import io.apicurio.registry.cli.common.OutputTypeMixin;
import io.apicurio.registry.cli.common.PaginationMixin;
import io.apicurio.registry.cli.utils.OutputBuffer;
import io.apicurio.registry.rest.client.wellknown.agents.AgentsRequestBuilder;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;

import java.util.List;

@Command(
        name = "agent",
        aliases = {"agents"},
        description = "Search for A2A agents by what their Agent Cards declare. An agent must match every filter."
)
public class SearchAgentsCommand extends AbstractCommand {

    @Option(
            names = {"--name"},
            description = "Filter by artifact name or ID (substring match)."
    )
    private String name;

    @Option(
            names = {"--skill"},
            description = "Filter by skill ID (exact match). Can be specified multiple times."
    )
    private List<String> skills;

    @Option(
            names = {"--capability"},
            description = "Filter by capability (e.g. streaming). Add ':false' to find agents without it. "
                    + "Can be specified multiple times."
    )
    private List<String> capabilities;

    @Option(
            names = {"--input-mode"},
            description = "Filter by default input mode (e.g. text). Can be specified multiple times."
    )
    private List<String> inputModes;

    @Option(
            names = {"--output-mode"},
            description = "Filter by default output mode (e.g. text). Can be specified multiple times."
    )
    private List<String> outputModes;

    @Option(
            names = {"--public-only"},
            description = "Return only the agents that are visible to everyone."
    )
    private boolean publicOnly;

    @Mixin
    private PaginationMixin pagination;

    @Mixin
    private OutputTypeMixin outputType;

    @Mixin
    private ColumnsMixin columns;

    @Override
    public void run(final OutputBuffer output) throws Exception {
        final var registryClient = client.getRegistryClient();
        final var agents = AgentUtil.discover(AgentFeature.A2A, () -> registryClient.wellKnown().agents()
                //noinspection ConstantConditions
                .get(r -> applyFilters(r.queryParameters)));
        AgentUtil.printAgents(output, agents, outputType, pagination, columns);
    }

    private void applyFilters(final AgentsRequestBuilder.GetQueryParameters params) {
        params.offset = (pagination.getPage() - 1) * pagination.getSize();
        params.limit = pagination.getSize();
        params.name = name;
        params.skill = toArray(skills);
        params.capability = toArray(capabilities);
        params.inputMode = toArray(inputModes);
        params.outputMode = toArray(outputModes);
        if (publicOnly) {
            params.publicOnly = true;
        }
    }

    private static String[] toArray(final List<String> values) {
        return values == null ? null : values.toArray(String[]::new);
    }
}
