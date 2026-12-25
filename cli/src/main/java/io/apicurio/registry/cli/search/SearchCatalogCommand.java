package io.apicurio.registry.cli.search;

import io.apicurio.registry.cli.agent.AgentFeature;
import io.apicurio.registry.cli.agent.AgentUtil;
import io.apicurio.registry.cli.common.AbstractCommand;
import io.apicurio.registry.cli.common.ColumnsMixin;
import io.apicurio.registry.cli.common.OutputTypeMixin;
import io.apicurio.registry.cli.common.PaginationMixin;
import io.apicurio.registry.cli.utils.OutputBuffer;
import io.apicurio.registry.rest.client.models.ArdFilter;
import io.apicurio.registry.rest.client.models.ArdSearchQuery;
import io.apicurio.registry.rest.client.models.ArdSearchRequest;
import io.apicurio.registry.rest.v3.beans.ArdSearchResponse;
import io.apicurio.registry.rest.v3.beans.ArdSearchResultEntry;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static io.apicurio.registry.cli.utils.Mapper.MAPPER;

/**
 * Searches the ARD (Agentic Resource Discovery) catalog that {@code acr agent catalog} shows.
 */
@Command(
        name = "catalog",
        description = "Search the ARD (Agentic Resource Discovery) catalog of agents, tools and skills"
)
public class SearchCatalogCommand extends AbstractCommand {

    @Parameters(
            index = "0",
            description = "Text to find in the artifact name or ID (substring match)."
    )
    private String text;

    @Option(
            names = {"--type"},
            description = "Filter by entry type: a media type or part of one (e.g. a2a-agent-card, "
                    + "mcp-server-card). Can be specified multiple times, to match any of the types."
    )
    private List<String> types;

    @Option(
            names = {"--tag"},
            description = "Filter by tag, which is a label of the artifact (format: key=value or key). "
                    + "Can be specified multiple times, to match any of the tags."
    )
    private List<String> tags;

    @Mixin
    private PaginationMixin pagination;

    @Mixin
    private OutputTypeMixin outputType;

    @Mixin
    private ColumnsMixin columns;

    @Override
    public void run(final OutputBuffer output) throws Exception {
        final var response = fetchPage();
        output.writeStdOutChunkWithException(out -> {
            switch (outputType.getOutputType()) {
                case json -> out.append(MAPPER.writeValueAsString(response)).append('\n');
                case table -> {
                    final var table = AgentUtil.catalogTable();
                    response.getResults().forEach(entry -> table.addRow(entry.getDisplayName(), entry.getType(),
                            entry.getIdentifier(), entry.getVersion(), entry.getDescription(), entry.getUrl()));
                    table.setSelectedColumns(columns.getColumns());
                    table.print(out);
                    if (response.getPageToken() != null) {
                        out.append("\nMore results are available. Use '--page ")
                                .append(pagination.getPage() + 1).append("' to see them.\n");
                    }
                }
            }
        });
    }

    /**
     * ARD pages are reached only through the token in the previous page, so walk to the requested one.
     */
    private ArdSearchResponse fetchPage() {
        final var registryClient = client.getRegistryClient();
        final var request = createRequest();
        for (int page = 1; page <= pagination.getPage(); page++) {
            final var response = AgentUtil.discover(AgentFeature.ARD,
                    () -> registryClient.wellKnown().ard().search().post(request));
            if (page == pagination.getPage()) {
                return convert(response);
            }
            if (response.getPageToken() == null) {
                break;
            }
            request.setPageToken(response.getPageToken());
        }
        // The requested page is past the last one.
        return new ArdSearchResponse();
    }

    private ArdSearchRequest createRequest() {
        final var query = new ArdSearchQuery();
        query.setText(text);
        final Map<String, Object> filters = new HashMap<>();
        if (types != null) {
            filters.put("type", types);
        }
        if (tags != null) {
            filters.put("tags", tags);
        }
        if (!filters.isEmpty()) {
            final var filter = new ArdFilter();
            filter.setAdditionalData(filters);
            query.setFilter(filter);
        }
        final var request = new ArdSearchRequest();
        request.setQuery(query);
        request.setPageSize(pagination.getSize());
        return request;
    }

    private static ArdSearchResponse convert(final io.apicurio.registry.rest.client.models.ArdSearchResponse response) {
        return ArdSearchResponse.builder()
                .results(AgentUtil.convertAll(response.getResults(), SearchCatalogCommand::convert))
                .pageToken(response.getPageToken())
                .build();
    }

    private static ArdSearchResultEntry convert(
            final io.apicurio.registry.rest.client.models.ArdSearchResultEntry entry) {
        return ArdSearchResultEntry.builder()
                .identifier(entry.getIdentifier())
                .displayName(entry.getDisplayName())
                .type(entry.getType())
                .url(entry.getUrl())
                .description(entry.getDescription())
                .tags(entry.getTags())
                .capabilities(entry.getCapabilities())
                .version(entry.getVersion())
                .updatedAt(entry.getUpdatedAt())
                .score(entry.getScore())
                .source(entry.getSource())
                .build();
    }
}
