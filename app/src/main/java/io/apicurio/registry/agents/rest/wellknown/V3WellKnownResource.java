package io.apicurio.registry.agents.rest.wellknown;

import io.apicurio.registry.logging.audit.AuditExempt;
import io.apicurio.registry.rest.v3.WellResource;
import io.apicurio.registry.rest.v3.beans.AgentCard;
import io.apicurio.registry.rest.v3.beans.AgentSearchResults;
import io.apicurio.registry.rest.v3.beans.AiCatalog;
import io.apicurio.registry.rest.v3.beans.ArdAgentsResponse;
import io.apicurio.registry.rest.v3.beans.ArdExploreRequest;
import io.apicurio.registry.rest.v3.beans.ArdExploreResponse;
import io.apicurio.registry.rest.v3.beans.ArdSearchRequest;
import io.apicurio.registry.rest.v3.beans.ArdSearchResponse;
import io.apicurio.registry.rest.v3.beans.McpCompatibleToolsResults;
import io.apicurio.registry.rest.v3.beans.McpToolCompatibilityResults;
import io.apicurio.registry.rest.v3.beans.McpToolSearchResults;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.core.Response;

import java.math.BigInteger;
import java.util.List;

/**
 * Thin delegate that serves well-known endpoints under {@code /apis/registry/v3/well-known}
 * so SDK clients can reach them using the standard v3 base URL. All calls forward to
 * {@link WellKnownResourceImpl} which also serves the canonical {@code /.well-known/} paths.
 */
@ApplicationScoped
public class V3WellKnownResource implements WellResource {

    @Inject
    WellKnownResourceImpl delegate;

    @Override
    public AgentCard getAgentCard() {
        return delegate.getAgentCard();
    }

    @Override
    public AgentCard getAgentCardForOrchestrate() {
        return delegate.getAgentCardForOrchestrate();
    }

    @Override
    public AgentSearchResults searchAgents(BigInteger offset, BigInteger limit,
            String name, List<String> skill, List<String> capability,
            List<String> inputMode, List<String> outputMode, Boolean publicOnly) {
        int off = offset != null ? offset.intValue() : 0;
        int lim = limit != null ? limit.intValue() : 20;
        return delegate.searchAgents(name, skill, capability, inputMode, outputMode, off, lim, publicOnly);
    }

    @Override
    public Response getRegisteredAgentCard(String groupId, String artifactId, String version) {
        return delegate.getRegisteredAgentCard(groupId, artifactId, version);
    }

    @Override
    public McpToolSearchResults searchMcpTools(BigInteger offset, BigInteger limit,
            String name, List<String> parameter) {
        String off = offset != null ? offset.toString() : "0";
        String lim = limit != null ? limit.toString() : "20";
        return delegate.searchMcpTools(name, parameter, off, lim);
    }

    @Override
    public Response getRegisteredMcpTool(String groupId, String artifactId, String version) {
        return delegate.getRegisteredMcpTool(groupId, artifactId, version);
    }

    @Override
    public McpCompatibleToolsResults findCompatibleTools(String groupId, String artifactId,
            String version, BigInteger offset, BigInteger limit) {
        return delegate.findCompatibleTools(groupId, artifactId, version, offset, limit);
    }

    @Override
    public McpToolCompatibilityResults getToolCompatibility(String groupId, String artifactId,
            String version, List<String> verdict, BigInteger offset, BigInteger limit) {
        return delegate.getToolCompatibility(groupId, artifactId, version, verdict, offset, limit);
    }

    @Override
    public Response getSchema(String schemaType, String version) {
        return delegate.getSchema(schemaType, version);
    }

    @Override
    public AiCatalog getAiCatalog() {
        return delegate.getAiCatalog();
    }

    @Override
    public AiCatalog getArdManifest() {
        return delegate.getArdManifest();
    }

    @Override
    @AuditExempt(reason = "Queries the agent catalog with the filter in the request body; changes nothing.")
    public ArdSearchResponse ardSearch(ArdSearchRequest data) {
        return delegate.ardSearch(data);
    }

    @Override
    public ArdAgentsResponse ardListAgents(String filter, String orderBy, BigInteger pageSize, String pageToken) {
        Integer size = pageSize != null ? pageSize.intValue() : 20;
        return delegate.ardListAgents(filter, orderBy, size, pageToken);
    }

    @Override
    @AuditExempt(reason = "Queries the agent catalog with the filter in the request body; changes nothing.")
    public ArdExploreResponse ardExplore(ArdExploreRequest data) {
        return delegate.ardExplore(data);
    }
}
