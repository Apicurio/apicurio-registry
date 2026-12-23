package io.apicurio.registry.cli.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.microsoft.kiota.ApiException;
import io.apicurio.registry.cli.common.CliException;
import io.apicurio.registry.cli.common.ColumnsMixin;
import io.apicurio.registry.cli.common.OutputTypeMixin;
import io.apicurio.registry.cli.common.PaginationMixin;
import io.apicurio.registry.cli.utils.OutputBuffer;
import io.apicurio.registry.cli.utils.TableBuilder;
import io.apicurio.registry.rest.client.models.ProblemDetails;
import io.apicurio.registry.rest.v3.beans.AgentCapabilities;
import io.apicurio.registry.rest.v3.beans.AgentInterface;
import io.apicurio.registry.rest.v3.beans.AgentSearchResult;
import io.apicurio.registry.rest.v3.beans.AgentSearchResults;
import io.apicurio.registry.rest.v3.beans.AiCatalog;
import io.apicurio.registry.rest.v3.beans.AiCatalogEntry;
import io.apicurio.registry.rest.v3.beans.AiCatalogHost;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

import static io.apicurio.registry.cli.common.CliException.SERVER_ERROR_RETURN_CODE;
import static io.apicurio.registry.cli.common.IdUtil.displayGroupId;
import static io.apicurio.registry.cli.utils.Columns.ARTIFACT_ID;
import static io.apicurio.registry.cli.utils.Columns.CREATED_ON;
import static io.apicurio.registry.cli.utils.Columns.DESCRIPTION;
import static io.apicurio.registry.cli.utils.Columns.GROUP_ID;
import static io.apicurio.registry.cli.utils.Columns.IDENTIFIER;
import static io.apicurio.registry.cli.utils.Columns.NAME;
import static io.apicurio.registry.cli.utils.Columns.OWNER;
import static io.apicurio.registry.cli.utils.Columns.SKILLS;
import static io.apicurio.registry.cli.utils.Columns.TYPE;
import static io.apicurio.registry.cli.utils.Columns.URL;
import static io.apicurio.registry.cli.utils.Columns.VERSION;
import static io.apicurio.registry.cli.utils.Conversions.convertToString;
import static io.apicurio.registry.cli.utils.Mapper.MAPPER;

/**
 * Shared by the commands that call the agent discovery ({@code /well-known}) endpoints.
 */
public final class AgentUtil {

    private AgentUtil() {
    }

    /**
     * Calls a discovery endpoint and explains a 404, which the server returns when the feature is off.
     * Only the Agent Card endpoint also returns it for something that was not found, and it is the only
     * one whose 404 the client can read: for the others the OpenAPI specification declares no 404
     * response, so the client reports the status code without the server's message.
     */
    public static <T> T discover(final AgentFeature feature, final Supplier<T> call) {
        try {
            return call.get();
        } catch (ApiException ex) {
            if (ex.getResponseStatusCode() != 404) {
                throw ex;
            }
            if (ex instanceof ProblemDetails problem && problem.getTitle() != null
                    && !problem.getTitle().endsWith(" is disabled")) {
                throw new CliException(problem.getTitle(), SERVER_ERROR_RETURN_CODE);
            }
            throw new CliException(feature.getLabel() + " support is disabled on the server. Ask the Registry "
                    + "administrator to set " + feature.getSetting()
                    + "=true (with apicurio.features.experimental.enabled=true).", SERVER_ERROR_RETURN_CODE);
        }
    }

    public static void printAgents(final OutputBuffer output,
                                   final io.apicurio.registry.rest.client.models.AgentSearchResults response,
                                   final OutputTypeMixin outputType, final PaginationMixin pagination,
                                   final ColumnsMixin columns) throws JsonProcessingException {
        final var results = convert(response);
        output.writeStdOutChunkWithException(out -> {
            switch (outputType.getOutputType()) {
                case json -> out.append(MAPPER.writeValueAsString(results)).append('\n');
                case table -> {
                    final var table = new TableBuilder();
                    table.addColumns(GROUP_ID, ARTIFACT_ID, NAME, DESCRIPTION, SKILLS, CREATED_ON, OWNER);
                    results.getAgents().forEach(agent -> table.addRow(
                            displayGroupId(agent.getGroupId()),
                            agent.getArtifactId(),
                            agent.getName(),
                            agent.getDescription(),
                            String.join(", ", agent.getSkills()),
                            agent.getCreatedOn() == null ? "" : convertToString(new Date(agent.getCreatedOn())),
                            agent.getOwner()));
                    table.setSelectedColumns(columns.getColumns());
                    table.setPagination(pagination.getPage(), pagination.getSize(), results.getCount());
                    table.print(out);
                }
            }
        });
    }

    /**
     * An empty table for catalog entries, with the columns in the order the rows are added.
     */
    public static TableBuilder catalogTable() {
        return new TableBuilder().addColumns(NAME, TYPE, IDENTIFIER, VERSION, DESCRIPTION, URL);
    }

    private static AgentSearchResults convert(
            final io.apicurio.registry.rest.client.models.AgentSearchResults results) {
        return AgentSearchResults.builder()
                .count(results.getCount())
                .agents(convertAll(results.getAgents(), AgentUtil::convert))
                .publicOnly(results.getPublicOnly())
                .build();
    }

    private static AgentSearchResult convert(final io.apicurio.registry.rest.client.models.AgentSearchResult agent) {
        return AgentSearchResult.builder()
                .groupId(agent.getGroupId())
                .artifactId(agent.getArtifactId())
                .name(agent.getName())
                .description(agent.getDescription())
                .version(agent.getVersion())
                .supportedInterfaces(convertAll(agent.getSupportedInterfaces(), AgentUtil::convert))
                .skills(convertAll(agent.getSkills(), Function.identity()))
                .capabilities(convert(agent.getCapabilities()))
                .createdOn(agent.getCreatedOn())
                .owner(agent.getOwner())
                .build();
    }

    private static AgentInterface convert(final io.apicurio.registry.rest.client.models.AgentInterface agentInterface) {
        return AgentInterface.builder()
                .url(agentInterface.getUrl())
                .protocolBinding(agentInterface.getProtocolBinding())
                .protocolVersion(agentInterface.getProtocolVersion())
                .tenant(agentInterface.getTenant())
                .build();
    }

    // Search results carry only the boolean capabilities; 'acr agent get' has the full card.
    private static AgentCapabilities convert(
            final io.apicurio.registry.rest.client.models.AgentCapabilities capabilities) {
        return capabilities == null ? null : AgentCapabilities.builder()
                .streaming(capabilities.getStreaming())
                .pushNotifications(capabilities.getPushNotifications())
                .extendedAgentCard(capabilities.getExtendedAgentCard())
                .build();
    }

    static AiCatalog convert(final io.apicurio.registry.rest.client.models.AiCatalog catalog) {
        final var host = catalog.getHost();
        return AiCatalog.builder()
                .specVersion(catalog.getSpecVersion())
                .host(host == null ? null : AiCatalogHost.builder()
                        .displayName(host.getDisplayName())
                        .identifier(host.getIdentifier())
                        .documentationUrl(host.getDocumentationUrl())
                        .logoUrl(host.getLogoUrl())
                        .build())
                .entries(convertAll(catalog.getEntries(), AgentUtil::convert))
                .build();
    }

    private static AiCatalogEntry convert(final io.apicurio.registry.rest.client.models.AiCatalogEntry entry) {
        return AiCatalogEntry.builder()
                .identifier(entry.getIdentifier())
                .displayName(entry.getDisplayName())
                .type(entry.getType())
                .url(entry.getUrl())
                .description(entry.getDescription())
                .tags(entry.getTags())
                .capabilities(entry.getCapabilities())
                .version(entry.getVersion())
                .updatedAt(entry.getUpdatedAt())
                .representativeQueries(entry.getRepresentativeQueries())
                .build();
    }

    /**
     * Converts a list from the client, which is null when the response leaves it out.
     */
    public static <S, T> List<T> convertAll(final List<S> source, final Function<S, T> converter) {
        return source == null ? new ArrayList<>() : source.stream().map(converter).toList();
    }
}
