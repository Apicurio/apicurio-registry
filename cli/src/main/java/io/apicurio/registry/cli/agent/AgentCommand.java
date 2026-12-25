package io.apicurio.registry.cli.agent;

import io.apicurio.registry.cli.common.AbstractCommand;
import io.apicurio.registry.cli.common.ColumnsMixin;
import io.apicurio.registry.cli.common.OutputTypeMixin;
import io.apicurio.registry.cli.common.PaginationMixin;
import io.apicurio.registry.cli.utils.OutputBuffer;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;

/**
 * Lists the A2A agents registered in Registry, across all groups.
 */
@Command(
        name = "agent",
        aliases = {"agents"},
        description = "Work with A2A agents",
        subcommands = {
                AgentCatalogCommand.class,
                AgentGetCommand.class
        }
)
public class AgentCommand extends AbstractCommand {

    @Mixin
    private PaginationMixin pagination;

    @Mixin
    private OutputTypeMixin outputType;

    @Mixin
    private ColumnsMixin columns;

    @Override
    public void run(final OutputBuffer output) throws Exception {
        final var registryClient = client.getRegistryClient();
        final var agents = AgentUtil.discover(AgentFeature.A2A, () -> registryClient.wellKnown().agents().get(r -> {
            //noinspection ConstantConditions
            r.queryParameters.offset = (pagination.getPage() - 1) * pagination.getSize();
            r.queryParameters.limit = pagination.getSize();
        }));
        AgentUtil.printAgents(output, agents, outputType, pagination, columns);
    }
}
