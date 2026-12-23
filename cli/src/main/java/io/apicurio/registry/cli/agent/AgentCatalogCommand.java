package io.apicurio.registry.cli.agent;

import io.apicurio.registry.cli.common.AbstractCommand;
import io.apicurio.registry.cli.common.ColumnsMixin;
import io.apicurio.registry.cli.common.OutputTypeMixin;
import io.apicurio.registry.cli.utils.OutputBuffer;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;

import static io.apicurio.registry.cli.utils.Mapper.MAPPER;

/**
 * Shows the ARD (Agentic Resource Discovery) manifest, which lists everything Registry publishes for
 * agents to discover: the agents, but also the MCP tools and skills.
 */
@Command(
        name = "catalog",
        description = "Show the ARD (Agentic Resource Discovery) catalog of the agents, tools and skills "
                + "that Registry publishes. Use 'acr search catalog' to search it."
)
public class AgentCatalogCommand extends AbstractCommand {

    @Mixin
    private OutputTypeMixin outputType;

    @Mixin
    private ColumnsMixin columns;

    @Override
    public void run(final OutputBuffer output) throws Exception {
        final var registryClient = client.getRegistryClient();
        final var catalog = AgentUtil.convert(AgentUtil.discover(AgentFeature.AI_CATALOG,
                () -> registryClient.wellKnown().ardJson().get()));
        output.writeStdOutChunkWithException(out -> {
            switch (outputType.getOutputType()) {
                case json -> out.append(MAPPER.writeValueAsString(catalog)).append('\n');
                case table -> {
                    final var table = AgentUtil.catalogTable();
                    catalog.getEntries().forEach(entry -> table.addRow(entry.getDisplayName(), entry.getType(),
                            entry.getIdentifier(), entry.getVersion(), entry.getDescription(), entry.getUrl()));
                    table.setSelectedColumns(columns.getColumns());
                    table.print(out);
                }
            }
        });
    }
}
