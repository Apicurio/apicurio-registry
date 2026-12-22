package io.apicurio.registry.agents.rest.wellknown;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.apicurio.registry.agents.a2a.A2AConfig;
import io.apicurio.registry.agents.a2a.RegistryAgentCardBuilder;
import io.apicurio.registry.agents.a2a.signature.AgentCardSignatureService;
import io.apicurio.registry.agents.content.extract.AgentCardStructuredContentExtractor;
import io.apicurio.registry.agents.signature.SignerIdentity;
import io.apicurio.registry.cdi.Current;
import io.apicurio.registry.extensions.AgentSearchHandler;
import io.apicurio.registry.model.GA;
import io.apicurio.registry.model.GAV;
import io.apicurio.registry.model.GroupId;
import io.apicurio.registry.model.VersionExpressionParser;
import io.apicurio.registry.rest.v3.beans.AgentCapabilities;
import io.apicurio.registry.rest.v3.beans.AgentCard;
import io.apicurio.registry.rest.v3.beans.AgentInterface;
import io.apicurio.registry.rest.v3.beans.AgentSearchResult;
import io.apicurio.registry.rest.v3.beans.AgentSearchResults;
import io.apicurio.registry.storage.RegistryStorage.RetrievalBehavior;
import io.apicurio.registry.storage.RegistryStorage;
import io.apicurio.registry.storage.dto.ArtifactVersionMetaDataDto;
import io.apicurio.registry.storage.dto.SearchFilter;
import io.apicurio.registry.storage.dto.SearchedArtifactDto;
import io.apicurio.registry.storage.dto.StoredArtifactVersionDto;
import io.apicurio.registry.storage.error.ArtifactNotFoundException;
import io.apicurio.registry.storage.error.VersionNotFoundException;
import io.apicurio.registry.types.ArtifactType;
import io.apicurio.registry.utils.StringUtil;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A2A Agent Card endpoints: the registry's own card, registered cards and agent search.
 */
@ApplicationScoped
public class AgentCardDiscovery implements AgentSearchHandler {

    private static final Logger log = LoggerFactory.getLogger(AgentCardDiscovery.class);

    static final ObjectMapper mapper = new ObjectMapper();
    private static final String FALSE_VALUE = "false";

    private static final Runnable NO_CHECKPOINT = () -> {
    };

    @Inject
    A2AConfig a2aConfig;

    @Inject
    RegistryAgentCardBuilder agentCardBuilder;

    @Inject
    @Current
    RegistryStorage storage;

    @Inject
    AiCatalogDiscovery aiCatalogDiscovery;

    @Inject
    WellKnownRequestSupport wellKnownRequestSupport;

    @Inject
    AgentCardSignatureService signatureService;

    public AgentCard getAgentCard() {
        if (!a2aConfig.isEnabled()) {
            throw new NotFoundException("A2A support is disabled");
        }

        String baseUrl = wellKnownRequestSupport.getBaseUrl();
        return agentCardBuilder.build(baseUrl);
    }

    public AgentCard getAgentCardForOrchestrate() {
        return getAgentCard();
    }

    public Response getRegisteredAgentCard(String groupId, String artifactId, String version) {
        if (!a2aConfig.isEnabled()) {
            throw new NotFoundException("A2A support is disabled");
        }

        GroupId gid = new GroupId(groupId);
        String rawGroupId = gid.getRawGroupIdWithNull();
        GA ga = new GA(rawGroupId, artifactId);

        try {
            // Resolve version expression (or default to "latest" branch)
            String versionExpression = StringUtil.isEmpty(version) ? "branch=latest" : version;
            GAV gav = VersionExpressionParser.parse(ga, versionExpression,
                    (g, branchId) -> storage.getBranchTip(g, branchId, RetrievalBehavior.SKIP_DISABLED_LATEST));

            // Get artifact content
            StoredArtifactVersionDto artifact = storage.getArtifactVersionContent(
                    gav.getRawGroupIdWithNull(), gav.getRawArtifactId(), gav.getRawVersionId());

            // Get metadata to verify artifact type
            ArtifactVersionMetaDataDto metadata = storage.getArtifactVersionMetaData(
                    gav.getRawGroupIdWithNull(), gav.getRawArtifactId(), gav.getRawVersionId());

            if (!ArtifactType.AGENT_CARD.equals(metadata.getArtifactType())) {
                throw new NotFoundException("Artifact is not an Agent Card");
            }

            return Response.ok(artifact.getContent().content(), "application/json").build();

        } catch (ArtifactNotFoundException | VersionNotFoundException e) {
            throw new NotFoundException("Agent Card not found: " + groupId + "/" + artifactId);
        }
    }

    public AgentSearchResults searchAgents(String name, List<String> skills, List<String> capabilities,
            List<String> inputModes, List<String> outputModes, Integer offset, Integer limit,
            Boolean publicOnly, String signedBy) {
        return searchAgents(name, skills, capabilities, inputModes, outputModes, offset, limit, publicOnly,
                signedBy, NO_CHECKPOINT);
    }

    /**
     * {@code checkpoint} runs before each candidate is read and converted, which is where the time
     * goes, so that a caller with a deadline can stop the search by throwing from it. A query that
     * is already running in the storage is not interrupted.
     */
    @Override
    public AgentSearchResults searchAgents(String name, List<String> skills, List<String> capabilities,
            List<String> inputModes, List<String> outputModes, Integer offset, Integer limit,
            Boolean publicOnly, Runnable checkpoint) {
        return searchAgents(name, skills, capabilities, inputModes, outputModes, offset, limit, publicOnly, null,
                checkpoint);
    }

    /**
     * @param signedBy when set, only cards with a signature that verifies now with the key of this
     *            {@code <key set URL>#<kid>} ({@link SignerIdentity}): the candidates are the cards whose
     *            signatures claim it, and each is verified
     */
    private AgentSearchResults searchAgents(String name, List<String> skills, List<String> capabilities,
            List<String> inputModes, List<String> outputModes, Integer offset, Integer limit,
            Boolean publicOnly, String signedBy, Runnable checkpoint) {
        if (!a2aConfig.isEnabled()) {
            throw new NotFoundException("A2A support is disabled");
        }

        boolean publicOnlyMode = Boolean.TRUE.equals(publicOnly);
        String baseUrl = wellKnownRequestSupport.getBaseUrl();
        String publisherDomain = wellKnownRequestSupport.resolvePublisherDomain();

        Set<SearchFilter> structureFilters = new HashSet<>();
        addStructureFilters(structureFilters, "skill", skills);
        addStructureFilters(structureFilters, "inputmode", inputModes);
        addStructureFilters(structureFilters, "outputmode", outputModes);
        addCapabilityFilters(structureFilters, capabilities);
        String signer = null;
        if (signedBy != null) {
            requireNonBlankStructuredFilter("signedBy", signedBy);
            SignerIdentity identity = parseSignedBy(signedBy);
            signer = identity.id();
            structureFilters.add(signerFilter(identity));
        }
        // Delegate candidate collection (including the single, shared visibility-filtering
        // implementation) to the same core that backs the AI Catalog / ARD endpoints.
        // Structured skill/capability/input-mode/output-mode filters have no equivalent in
        // AiCatalogEntry, so they are evaluated afterwards against each surviving candidate's
        // Agent Card content.
        // Each candidate's content is read once, when it is collected, and reused below.
        List<AiCatalogDiscovery.AiCatalogCandidate> matched = new ArrayList<>();
        for (AiCatalogDiscovery.AiCatalogCandidate candidate : aiCatalogDiscovery.collectAgentCandidates(baseUrl,
                publisherDomain, name, structureFilters, publicOnlyMode, checkpoint)) {
            checkpoint.run();
            if (matchesAgentStructuredFilters(candidate.content, skills, capabilities, inputModes, outputModes)
                    && (signer == null || isVerifiedSigner(candidate.rawContent, signer))) {
                matched.add(candidate);
            }
        }

        int total = matched.size();
        int safeOffset = Math.max(0, Math.min(offset, total));
        int safeLimit = Math.max(1, Math.min(limit, 500));
        int toIndex = Math.min(safeOffset + safeLimit, total);
        List<AgentSearchResult> agents = new ArrayList<>();
        for (AiCatalogDiscovery.AiCatalogCandidate candidate : matched.subList(safeOffset, toIndex)) {
            checkpoint.run();
            agents.add(convertToAgentSearchResult(candidate.artifact, candidate.content, candidate.rawContent));
        }

        return AgentSearchResults.builder()
                .count(total)
                .agents(agents)
                .publicOnly(publicOnlyMode ? Boolean.TRUE : null)
                .build();
    }

    private void addCapabilityFilters(Set<SearchFilter> structureFilters, List<String> capabilities) {
    if (capabilities != null) {
        for (String capability : capabilities) {
            requireNonBlankStructuredFilter("capability", capability);
            String[] parts = capability.split(":", 2);
            requireNonBlankStructuredFilter("capability", parts[0]);
            if (parts.length == 2 && !"true".equals(parts[1]) && !FALSE_VALUE.equals(parts[1])) {
                throw new BadRequestException("Capability filter must use true or false");
            }
            SearchFilter filter = SearchFilter.ofStructure("agent_card:capability:" + parts[0]);
            structureFilters.add(parts.length == 2 && FALSE_VALUE.equals(parts[1]) ? filter.negated() : filter);
        }
    }
    }

    /**
     * Evaluates the {@code skill}/{@code capability}/{@code inputMode}/{@code outputMode}
     * structured filters accepted by {@link #searchAgents} against an artifact's Agent Card
     * content. All requested values must match (AND semantics), mirroring the previous
     * per-filter storage-index semantics. A {@code capability} value may be suffixed with
     * {@code :false} to require the capability be absent/disabled (default {@code true}).
     */
    private boolean matchesAgentStructuredFilters(JsonNode root, List<String> skills,
            List<String> capabilities, List<String> inputModes, List<String> outputModes) {
        boolean hasSkills = skills != null && !skills.isEmpty();
        boolean hasCapabilities = capabilities != null && !capabilities.isEmpty();
        boolean hasInputModes = inputModes != null && !inputModes.isEmpty();
        boolean hasOutputModes = outputModes != null && !outputModes.isEmpty();
        if (!hasSkills && !hasCapabilities && !hasInputModes && !hasOutputModes) {
            return true;
        }

        if (hasSkills && !extractAgentCardSkillIds(root).containsAll(skills)) {
            return false;
        }

        if (hasCapabilities && !matchesCapabilities(root.path("capabilities"), capabilities)) {
            return false;
        }

        if (hasInputModes && !containsAllTextValues(root.path("defaultInputModes"), inputModes)) {
            return false;
        }

        if (hasOutputModes && !containsAllTextValues(root.path("defaultOutputModes"), outputModes)) {
            return false;
        }

        return true;
    }

    private static boolean matchesCapabilities(JsonNode capabilitiesNode, List<String> capabilities) {
        for (String capability : capabilities) {
            String[] parts = capability.split(":", 2);
            String capKey = parts[0];
            String capValue = parts.length > 1 ? parts[1] : "true";
            boolean expected = !FALSE_VALUE.equals(capValue);
            if (capabilitiesNode.path(capKey).asBoolean(false) != expected) {
                return false;
            }
        }
        return true;
    }

    /**
     * Returns {@code true} if every value in {@code required} is present among the textual
     * elements of {@code arrayNode}.
     */
    private boolean containsAllTextValues(JsonNode arrayNode, List<String> required) {
        List<String> values = new ArrayList<>();
        if (arrayNode.isArray()) {
            for (JsonNode value : arrayNode) {
                if (value.isTextual()) {
                    values.add(value.asText());
                }
            }
        }
        return values.containsAll(required);
    }

    /**
     * A bare {@code kid} is refused rather than matched against every key set: {@code kid}s are chosen by
     * key set publishers and can collide, so which signer it means would depend on the key sets trusted
     * at the time of the query.
     */
    private static SignerIdentity parseSignedBy(String signedBy) {
        try {
            return SignerIdentity.parse(signedBy.trim());
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("Parameter 'signedBy' must be '<key set URL>#<kid>', as reported in "
                    + "verifiedSigners: " + e.getMessage());
        }
    }

    /**
     * The index holds claims only: the {@code kid} of every signature, and {@code <jku>#<kid>} for those
     * naming a {@code jku}. A signature verified with a configured key set names no {@code jku}, so for a
     * configured key set the candidates are the cards claiming the {@code kid}.
     */
    private SearchFilter signerFilter(SignerIdentity signer) {
        boolean configured = signatureService.isConfiguredKeySet(signer.keySet());
        return configured
                ? SearchFilter.ofStructure("agent_card:" + AgentCardStructuredContentExtractor.SIGNER_KIND + ":"
                        + signer.kid())
                : SearchFilter.ofStructure("agent_card:" + AgentCardStructuredContentExtractor.SIGNER_JKU_KIND
                        + ":" + signer.id());
    }

    private boolean isVerifiedSigner(String rawContent, String signer) {
        List<String> verified = signatureService.verifiedSigners(rawContent);
        return verified != null && verified.contains(signer);
    }

    /**
     * Converts a searched artifact DTO into an agent search result by fetching and parsing the latest
     * version content to extract skills and capabilities.
     */
    private AgentSearchResult convertToAgentSearchResult(SearchedArtifactDto artifact, JsonNode root,
            String rawContent) {
        List<String> skills = new ArrayList<>(extractAgentCardSkillIds(root));
        List<AgentInterface> supportedInterfaces = new ArrayList<>();
        JsonNode interfacesNode = root.path("supportedInterfaces");
        if (interfacesNode.isArray()) {
            for (JsonNode iface : interfacesNode) {
                AgentInterface agentInterface = AgentInterface.builder()
                        .url(iface.has("url") ? iface.get("url").asText() : null)
                        .protocolBinding(iface.has("protocolBinding") ? iface.get("protocolBinding").asText() : null)
                        .protocolVersion(iface.has("protocolVersion") ? iface.get("protocolVersion").asText() : null)
                        .build();
                supportedInterfaces.add(agentInterface);
            }
        }
        JsonNode capabilitiesNode = root.path("capabilities");
        boolean streaming = capabilitiesNode.path("streaming").asBoolean(false);
        boolean pushNotifications = capabilitiesNode.path("pushNotifications").asBoolean(false);

        return AgentSearchResult.builder()
                .groupId(new GroupId(artifact.getGroupId()).getRawGroupIdWithDefaultString())
                .artifactId(artifact.getArtifactId())
                .name(artifact.getName())
                .description(artifact.getDescription())
                .owner(artifact.getOwner())
                .createdOn(artifact.getCreatedOn().getTime())
                .supportedInterfaces(supportedInterfaces)
                .skills(skills)
                .capabilities(AgentCapabilities.builder()
                        .streaming(streaming)
                        .pushNotifications(pushNotifications)
                        .build())
                .verifiedSigners(signatureService.verifiedSigners(rawContent))
                .build();
    }

    /**
     * Extracts the {@code id} of every entry in an Agent Card's {@code skills[]} array.
     * Shared by {@link #convertToAgentSearchResult(SearchedArtifactDto, JsonNode, String)} and the AI Catalog /
     * ARD entry-building helpers below.
     */
    List<String> extractAgentCardSkillIds(JsonNode root) {
        List<String> skillIds = new ArrayList<>();
        JsonNode skillsNode = root.path("skills");
        if (skillsNode.isArray()) {
            for (JsonNode skill : skillsNode) {
                if (skill.has("id") && skill.get("id").isTextual()) {
                    skillIds.add(skill.get("id").asText());
                }
            }
        }
        return skillIds;
    }

    private void addStructureFilters(Set<SearchFilter> filters, String kind, List<String> values) {
        if (values != null) {
            for (String value : values) {
                requireNonBlankStructuredFilter(kind, value);
                filters.add(SearchFilter.ofStructure("agent_card:" + kind + ":" + value));
            }
        }
    }

    private void requireNonBlankStructuredFilter(String parameter, String value) {
        if (value == null || value.isBlank()) {
            throw new BadRequestException("Structured filter '" + parameter + "' must not be blank");
        }
    }
}
