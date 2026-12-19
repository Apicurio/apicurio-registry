package io.apicurio.registry.rest.v3.impl;

import io.apicurio.registry.rest.v3.beans.McpToolImportJobStatus;
import io.apicurio.registry.rest.v3.beans.McpToolImportRequest;
import io.apicurio.registry.extensions.AgentInventorySyncHandler;
import io.apicurio.registry.extensions.McpToolImportHandler;
import io.apicurio.registry.auth.Authorized;
import io.apicurio.registry.auth.AuthorizedLevel;
import io.apicurio.registry.auth.AuthorizedResource;
import io.apicurio.registry.auth.AuthorizedStyle;
import io.apicurio.registry.auth.ISearchAuthorizer;
import io.apicurio.registry.auth.OwnershipTransferAuthorizer;
import io.apicurio.registry.content.ContentHandle;
import io.apicurio.registry.contracts.ContractLabels;
import io.apicurio.registry.storage.dto.PromotionStage;
import io.apicurio.registry.contracts.odcs.OdcsContract;
import io.apicurio.registry.contracts.odcs.OdcsParser;
import io.apicurio.registry.contracts.odcs.OdcsExporter;
import io.apicurio.registry.contracts.odcs.OdcsParseException;
import io.apicurio.registry.contracts.odcs.OdcsProjectionEngine;
import io.apicurio.registry.contracts.odcs.OdcsProjectionResult;
import io.apicurio.registry.contracts.odcs.OdcsSchema;
import io.apicurio.registry.contracts.odcs.OdcsSchemaLocations;
import io.apicurio.registry.contracts.tags.InlineFieldTagService;
import io.apicurio.registry.rest.v3.beans.OdcsContractResult;
import io.apicurio.registry.rest.v3.beans.OdcsContractSummary;
import io.apicurio.registry.rest.v3.beans.OdcsProjectionSummary;
import io.apicurio.registry.content.TypedContent;
import io.apicurio.registry.content.refs.ExternalReference;
import io.apicurio.registry.content.refs.ReferenceFinder;
import io.apicurio.registry.content.refs.ReferenceFinderException;
import io.apicurio.registry.references.auto.ReferenceAutoMatchException;
import io.apicurio.registry.references.auto.ReferenceMatch;
import io.apicurio.registry.references.auto.ReferenceMatcher;
import io.apicurio.registry.logging.Logged;
import io.apicurio.registry.logging.audit.Audited;
import io.apicurio.registry.metrics.health.liveness.ResponseErrorLivenessCheck;
import io.apicurio.registry.metrics.health.readiness.ResponseTimeoutReadinessCheck;
import io.apicurio.registry.model.BranchId;
import io.apicurio.registry.model.GA;
import io.apicurio.registry.model.GAV;
import io.apicurio.registry.model.GroupId;
import io.apicurio.registry.model.VersionExpressionParser;
import io.apicurio.registry.model.VersionId;
import io.apicurio.registry.rest.ConflictException;
import io.apicurio.registry.rest.MethodMetadata;
import io.apicurio.registry.rest.MissingRequiredParameterException;
import io.apicurio.registry.rest.ParameterValidationUtils;
import io.apicurio.registry.rest.RestConfig;
import io.apicurio.registry.rest.cache.strategy.VersionContentCacheStrategy;
import io.apicurio.registry.rest.cache.strategy.interceptor.VersionContentCache;
import io.apicurio.registry.rest.v3.GroupsResource;
import io.apicurio.registry.rest.v3.beans.*;
import io.apicurio.registry.rest.v3.impl.shared.ProtobufExporter;
import io.apicurio.registry.rules.RuleApplicationType;
import io.apicurio.registry.rules.RulesService;
import io.apicurio.registry.extensions.ArtifactVersionWriteHook;
import io.apicurio.registry.extensions.ContentPlan;
import io.apicurio.registry.extensions.PromptRenderHandler;
import io.apicurio.registry.extensions.VersionWriteContext;
import io.apicurio.registry.storage.RegistryStorage.RetrievalBehavior;
import io.apicurio.registry.storage.dto.*;
import io.apicurio.registry.storage.error.ArtifactAlreadyExistsException;
import io.apicurio.registry.storage.error.ArtifactNotFoundException;
import io.apicurio.registry.storage.error.BranchNotFoundException;
import io.apicurio.registry.storage.error.ContentNotFoundException;
import io.apicurio.registry.storage.error.GroupNotFoundException;
import io.apicurio.registry.storage.error.InvalidArtifactIdException;
import io.apicurio.registry.storage.error.InvalidArtifactTypeException;
import io.apicurio.registry.storage.error.InvalidContentException;
import io.apicurio.registry.storage.error.InvalidGroupIdException;
import io.apicurio.registry.storage.error.VersionNotFoundException;
import io.apicurio.registry.references.AuthorizingReferenceLoader;
import io.apicurio.registry.references.ReferenceResolution;
import io.apicurio.registry.storage.impl.sql.RegistryStorageContentUtils;
import io.apicurio.registry.types.ArtifactType;
import io.apicurio.registry.types.ContentTypes;
import io.apicurio.registry.types.ReferenceGraphDirection;
import io.apicurio.registry.types.ReferenceType;
import io.apicurio.registry.types.RuleType;
import io.apicurio.registry.types.VersionState;
import io.apicurio.registry.types.provider.ArtifactTypeUtilProvider;
import io.apicurio.registry.types.provider.ArtifactTypeUtilProviderFactory;
import io.apicurio.registry.util.ArtifactIdBinding;
import io.apicurio.registry.util.ArtifactIdGenerator;
import io.apicurio.registry.util.ArtifactTypeUtil;
import io.apicurio.registry.utils.ArtifactIdValidator;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.interceptor.Interceptors;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.HttpMethod;
import jakarta.ws.rs.NotAllowedException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriBuilder;
import org.apache.commons.lang3.tuple.Pair;

import java.math.BigInteger;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.InputStream;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import static io.apicurio.registry.rest.MethodParameterKeys.MPK_ARTIFACT_ID;
import static io.apicurio.registry.rest.MethodParameterKeys.MPK_CANONICAL;
import static io.apicurio.registry.rest.MethodParameterKeys.MPK_EDITABLE_METADATA;
import static io.apicurio.registry.rest.MethodParameterKeys.MPK_GROUP_ID;
import static io.apicurio.registry.rest.MethodParameterKeys.MPK_IF_EXISTS;
import static io.apicurio.registry.rest.MethodParameterKeys.MPK_REF_TYPE;
import static io.apicurio.registry.rest.MethodParameterKeys.MPK_RULE;
import static io.apicurio.registry.rest.MethodParameterKeys.MPK_RULE_TYPE;
import static io.apicurio.registry.rest.MethodParameterKeys.MPK_VERSION;
import static io.apicurio.registry.rest.ParameterValidationUtils.normalizeLimitUnbounded;
import static io.apicurio.registry.rest.ParameterValidationUtils.normalizeOffset;
import static io.apicurio.registry.rest.cache.HttpCaching.caching;
import static io.apicurio.registry.rest.headers.Headers.checkIfDeprecated;
import static io.apicurio.registry.references.ReferenceResolution.recursivelyResolveReferenceContentIds;
import static io.apicurio.registry.utils.Cell.cellWithLoader;
import static java.util.stream.Collectors.toList;

/**
 * Implements the {@link GroupsResource} JAX-RS interface.
 */
@ApplicationScoped
@Interceptors({ResponseErrorLivenessCheck.class, ResponseTimeoutReadinessCheck.class})
@Logged
// TODO: Split this into multiple implementation classes, similar to the storage repositories.
public class GroupsResourceImpl extends AbstractResourceImpl implements GroupsResource {

    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();
    private static final String EMPTY_CONTENT_ERROR_MESSAGE = "Empty content is not allowed.";
    private static final String COMPATIBILITY_GROUP_FIELD = "compatibilityGroup";
    private static final String RECORD_FIELD = "record";
    private static final String CONTRACT_ID_PARAM = "contractId";
    private static final String ARTIFACT_ID_PARAM = "artifactId";
    private static final String GROUP_ID_PARAM = "groupId";
    private static final String VERSION_PARAM = "version";
    @SuppressWarnings("unused")
    private static final Integer GET_GROUPS_LIMIT = 1000;

    @Inject
    RulesService rulesService;

    @Inject
    Instance<McpToolImportHandler> mcpToolImportHandler;

    @Inject
    Instance<AgentInventorySyncHandler> agentInventorySyncHandler;

    @Inject
    ArtifactTypeUtilProviderFactory factory;

    @Inject
    ReferenceMatcher referenceMatcher;

    @Inject
    ArtifactIdGenerator idGenerator;

    @Inject
    RegistryStorageContentUtils contentUtils;

    @Inject
    RestConfig restConfig;

    @Inject
    SecurityIdentity securityIdentity;

    @Inject
    OwnershipTransferAuthorizer ownershipTransferAuthorizer;

    @Inject
    Instance<ArtifactVersionWriteHook> writeHooks;

    @Inject
    Instance<PromptRenderHandler> promptRenderHandler;

    @Inject
    ProtobufExporter protobufExporter;



    @Inject
    io.apicurio.registry.contracts.ContractMetadataMapper contractMetadataMapper;

    @Inject
    io.apicurio.registry.contracts.ContractMetadataValidator contractMetadataValidator;

    @Inject
    OdcsParser odcsParser;

    @Inject
    OdcsProjectionEngine odcsProjectionEngine;

    @Inject
    OdcsExporter odcsExporter;

    @Inject
    io.apicurio.registry.contracts.promotion.PromotionService promotionService;

    @Inject
    io.apicurio.registry.contracts.quality.QualityScoreCalculator qualityScoreCalculator;

    @Inject
    io.apicurio.registry.contracts.rules.RuleExecutionService ruleExecutionService;

    @Inject
    io.apicurio.registry.contracts.compatibility.CompatibilityGroupService compatibilityGroupService;

    @Inject
    io.apicurio.registry.contracts.migration.MigrationRuleService migrationRuleService;

    @Inject
    io.apicurio.registry.contracts.audit.ContractAuditService contractAuditService;

    @Inject
    InlineFieldTagService inlineFieldTagService;

    @Inject
    ISearchAuthorizer searchAuthorizer;

    @Inject
    SearchResultPermissions searchResultPermissions;


    /**
     * @see io.apicurio.registry.rest.v3.GroupsResource#getArtifactVersionReferences(java.lang.String,
     *      java.lang.String, java.lang.String, io.apicurio.registry.types.ReferenceType)
     */
    @Override
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Read)
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID, "1", MPK_ARTIFACT_ID, "2", MPK_VERSION, "3", MPK_REF_TYPE})
    @VersionContentCache(versionExpressionParam = MPK_VERSION, refTypeParam = MPK_REF_TYPE)
    public List<ArtifactReference> getArtifactVersionReferences(String groupId, String artifactId,
            String versionExpression, ReferenceType refType) {

        var gav = VersionExpressionParser.parse(new GA(groupId, artifactId), versionExpression,
                (ga, branchId) -> storage.getBranchTip(ga, branchId, RetrievalBehavior.ALL_STATES));

        if (refType == null || refType == ReferenceType.OUTBOUND) {
            return storage
                    .getArtifactVersionContent(gav.getRawGroupIdWithNull(), gav.getRawArtifactId(),
                            gav.getRawVersionId())
                    .getReferences().stream().map(V3ApiUtil::referenceDtoToReference).collect(toList());
        } else {
            // Inbound references point from other artifacts: only list those the caller may read
            return storage
                    .getInboundArtifactReferences(gav.getRawGroupIdWithNull(), gav.getRawArtifactId(),
                            gav.getRawVersionId())
                    .stream().filter(ref -> searchAuthorizer.canReadArtifact(ref.getGroupId(), ref.getArtifactId()))
                    .map(V3ApiUtil::referenceDtoToReference).collect(toList());
        }
    }

    /**
     * @see io.apicurio.registry.rest.v3.GroupsResource#getArtifactVersionReferencesGraph(java.lang.String,
     *      java.lang.String, java.lang.String, io.apicurio.registry.types.ReferenceGraphDirection,
     *      java.math.BigInteger)
     */
    @Override
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Read)
    public ReferenceGraph getArtifactVersionReferencesGraph(String groupId, String artifactId,
            String versionExpression, ReferenceGraphDirection direction, BigInteger depth) {

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter("versionExpression", versionExpression);

        // Check if the artifact exists first to provide the correct exception type
        if (!storage.isArtifactExists(new GroupId(groupId).getRawGroupIdWithNull(), artifactId)) {
            throw new ArtifactNotFoundException(groupId, artifactId);
        }

        var gav = VersionExpressionParser.parse(new GA(groupId, artifactId), versionExpression,
                (ga, branchId) -> storage.getBranchTip(ga, branchId, RetrievalBehavior.SKIP_DISABLED_LATEST));

        // Default direction to OUTBOUND if not specified
        if (direction == null) {
            direction = ReferenceGraphDirection.OUTBOUND;
        }

        // Default depth to 3 if not specified
        int maxDepth = (depth != null) ? depth.intValue() : 3;
        if (maxDepth == 0) {
            maxDepth = Integer.MAX_VALUE; // 0 means unlimited
        }

        // Get the root artifact metadata
        ArtifactVersionMetaDataDto rootMetadata = storage.getArtifactVersionMetaData(
                gav.getRawGroupIdWithNull(), gav.getRawArtifactId(), gav.getRawVersionId());

        // Build the graph
        return buildReferenceGraph(gav.getRawGroupIdWithNull(), gav.getRawArtifactId(),
                gav.getRawVersionId(), rootMetadata, direction, maxDepth);
    }

    /**
     * Builds a reference graph starting from the given artifact version.
     */
    private ReferenceGraph buildReferenceGraph(String groupId, String artifactId, String version,
            ArtifactVersionMetaDataDto rootMetadata, ReferenceGraphDirection direction, int maxDepth) {

        // Track nodes already added to the graph (version-level), together with the shallowest depth
        // each of them has had its own references expanded at. A node first reached at the depth
        // limit has its references cut off, so it has to be expanded again when a shorter path to it
        // turns up later. Integer.MAX_VALUE means the node is in the graph but was never expanded.
        Map<String, Integer> expandedAt = new HashMap<>();
        // Cache each node's reference list for the duration of this graph build. A node can be
        // expanded more than once, and the stored references cannot change while a single request is
        // being served, so each node only has to be read from storage once.
        Map<String, List<ArtifactReferenceDto>> outboundReferences = new HashMap<>();
        Map<String, List<ArtifactReferenceDto>> inboundReferences = new HashMap<>();
        // Track current path of artifact *versions* for cycle detection (version-level, not just
        // artifact-level: A@2 -> B@1 -> A@1 is a valid chain, not a cycle, because A@1 and A@2 are
        // different nodes in the version graph and A@1 has no path back to A@2).
        // A cycle exists only when the traversal reaches the same artifact version again.
        Set<String> currentPath = new HashSet<>();
        Set<String> cycleNodes = new HashSet<>();

        // Create the root node
        String rootNodeId = createNodeId(groupId, artifactId, version);
        ReferenceGraphNode rootNode = ReferenceGraphNode.builder()
                .id(rootNodeId)
                .groupId(groupId != null ? groupId : "default")
                .artifactId(artifactId)
                .version(version)
                .artifactType(rootMetadata.getArtifactType())
                .name(rootMetadata.getName())
                .isRoot(true)
                .isCycleNode(false)
                .build();

        // Collect all nodes and edges
        List<ReferenceGraphNode> nodes = new java.util.ArrayList<>();
        List<ReferenceGraphEdge> edges = new java.util.ArrayList<>();
        nodes.add(rootNode);
        expandedAt.put(rootNodeId, 0);
        currentPath.add(rootNodeId);

        // Track the actual max depth reached
        int[] actualMaxDepth = {0};

        // Traverse the graph
        if (direction == ReferenceGraphDirection.OUTBOUND || direction == ReferenceGraphDirection.BOTH) {
            traverseOutboundReferences(groupId, artifactId, version, rootNodeId, nodes, edges,
                    expandedAt, outboundReferences, currentPath, cycleNodes, 1, maxDepth, actualMaxDepth);
        }
        if (direction == ReferenceGraphDirection.INBOUND || direction == ReferenceGraphDirection.BOTH) {
            traverseInboundReferences(groupId, artifactId, version, rootNodeId, nodes, edges,
                    expandedAt, inboundReferences, currentPath, cycleNodes, 1, maxDepth, actualMaxDepth);
        }

        // Mark cycle nodes
        for (ReferenceGraphNode node : nodes) {
            if (cycleNodes.contains(node.getId())) {
                node.setIsCycleNode(true);
            }
        }

        // A node can be expanded more than once, once per shorter path found to it, so the same
        // reference can be reported more than once. Keep the first occurrence of each edge.
        List<ReferenceGraphEdge> uniqueEdges = new ArrayList<>();
        Set<List<String>> knownEdges = new HashSet<>();
        for (ReferenceGraphEdge edge : edges) {
            // Compare the parts rather than a concatenated string, so a null reference name stays
            // distinct from an empty one instead of both collapsing to the same key.
            List<String> edgeKey = Arrays.asList(edge.getSourceNodeId(), edge.getTargetNodeId(),
                    edge.getName());
            if (knownEdges.add(edgeKey)) {
                uniqueEdges.add(edge);
            }
        }

        // Build metadata
        ReferenceGraphMetadata metadata = ReferenceGraphMetadata.builder()
                .totalNodes(nodes.size())
                .totalEdges(uniqueEdges.size())
                .maxDepth(actualMaxDepth[0])
                .hasCycles(!cycleNodes.isEmpty())
                .build();

        return ReferenceGraph.builder()
                .root(rootNode)
                .nodes(nodes)
                .edges(uniqueEdges)
                .metadata(metadata)
                .build();
    }

    /**
     * Traverses outbound references (artifacts that this version references).
     */
    private void traverseOutboundReferences(String groupId, String artifactId, String version,
            String sourceNodeId, List<ReferenceGraphNode> nodes, List<ReferenceGraphEdge> edges,
            Map<String, Integer> expandedAt, Map<String, List<ArtifactReferenceDto>> outboundReferences,
            Set<String> currentPath, Set<String> cycleNodes,
            int currentDepth, int maxDepth, int[] actualMaxDepth) {

        if (currentDepth > maxDepth) {
            return;
        }

        try {
            List<ArtifactReferenceDto> references = loadOutboundReferences(groupId, artifactId, version,
                    sourceNodeId, outboundReferences);

            if (references.isEmpty()) {
                return;
            }

            actualMaxDepth[0] = Math.max(actualMaxDepth[0], currentDepth);

            for (ArtifactReferenceDto ref : references) {
                String refGroupId = ref.getGroupId();
                String refArtifactId = ref.getArtifactId();
                String refVersion = ref.getVersion();
                String targetNodeId = createNodeId(refGroupId, refArtifactId, refVersion);
                // The referenced coordinates are part of this (readable) version's content, but
                // the referenced artifact's metadata and its own references are only shown to
                // callers who may read it
                boolean readable = searchAuthorizer.canReadArtifact(refGroupId, refArtifactId);

                // Add edge
                ReferenceGraphEdge edge = ReferenceGraphEdge.builder()
                        .sourceNodeId(sourceNodeId)
                        .targetNodeId(targetNodeId)
                        .name(ref.getName())
                        .build();
                edges.add(edge);

                // Check for cycle: same artifact *version* appears in current path (not just
                // visited globally, and not merely the same artifact at a different version)
                boolean isCycle = markCycle(currentPath, targetNodeId, cycleNodes, targetNodeId, sourceNodeId);

                // Add the node the first time this exact version is seen (avoid duplicate nodes).
                // A reference that does not exist or is not readable gets a placeholder node.
                addNodeIfNew(nodes, expandedAt, targetNodeId, refGroupId, refArtifactId, refVersion,
                        isCycle, readable);

                // Don't traverse through a cycle node, or into an artifact the caller may not read
                if (isCycle || !readable) {
                    continue;
                }

                // Expand the node's own references only when this is the shallowest depth it has
                // been reached at. Reaching it again on a shorter path leaves room for references
                // that the earlier, deeper visit had to cut off.
                if (expandedAt.get(targetNodeId) <= currentDepth) {
                    continue;
                }
                expandedAt.put(targetNodeId, currentDepth);

                // Add to current path before recursing, remove after (backtracking)
                currentPath.add(targetNodeId);
                traverseOutboundReferences(refGroupId, refArtifactId, refVersion, targetNodeId,
                        nodes, edges, expandedAt, outboundReferences, currentPath, cycleNodes,
                        currentDepth + 1, maxDepth, actualMaxDepth);
                currentPath.remove(targetNodeId);
            }
        } catch (Exception e) {
            // Artifact content might not be accessible. Remember that, so re-expanding this node
            // does not retry the same failing lookup.
            outboundReferences.putIfAbsent(sourceNodeId, Collections.emptyList());
        }
    }

    /**
     * @return the version metadata, or null if the version does not exist
     */
    private ArtifactVersionMetaDataDto findVersionMetaData(String groupId, String artifactId, String version) {
        try {
            return storage.getArtifactVersionMetaData(groupId, artifactId, version);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Traverses inbound references (artifacts that reference this version).
     */
    private void traverseInboundReferences(String groupId, String artifactId, String version,
            String targetNodeId, List<ReferenceGraphNode> nodes, List<ReferenceGraphEdge> edges,
            Map<String, Integer> expandedAt, Map<String, List<ArtifactReferenceDto>> inboundReferences,
            Set<String> currentPath, Set<String> cycleNodes,
            int currentDepth, int maxDepth, int[] actualMaxDepth) {

        if (currentDepth > maxDepth) {
            return;
        }

        try {
            List<ArtifactReferenceDto> inboundRefs = loadInboundReferences(groupId, artifactId, version,
                    targetNodeId, inboundReferences);

            if (inboundRefs.isEmpty()) {
                return;
            }

            actualMaxDepth[0] = Math.max(actualMaxDepth[0], currentDepth);

            for (ArtifactReferenceDto ref : inboundRefs) {
                String refGroupId = ref.getGroupId();
                String refArtifactId = ref.getArtifactId();
                String refVersion = ref.getVersion();
                String sourceNodeId = createNodeId(refGroupId, refArtifactId, refVersion);

                // Add edge (inbound: source references target)
                ReferenceGraphEdge edge = ReferenceGraphEdge.builder()
                        .sourceNodeId(sourceNodeId)
                        .targetNodeId(targetNodeId)
                        .name(ref.getName())
                        .build();
                edges.add(edge);

                // Check for cycle: same artifact *version* appears in current path (not just
                // visited globally, and not merely the same artifact at a different version)
                boolean isCycle = markCycle(currentPath, sourceNodeId, cycleNodes, sourceNodeId, targetNodeId);

                // Add the node the first time this exact version is seen (avoid duplicate nodes).
                // A reference that might not exist gets a placeholder node.
                addNodeIfNew(nodes, expandedAt, sourceNodeId, refGroupId, refArtifactId, refVersion,
                        isCycle, true);

                // Don't traverse through a cycle node
                if (isCycle) {
                    continue;
                }

                // Expand the node's own references only when this is the shallowest depth it has
                // been reached at. Reaching it again on a shorter path leaves room for references
                // that the earlier, deeper visit had to cut off.
                if (expandedAt.get(sourceNodeId) <= currentDepth) {
                    continue;
                }
                expandedAt.put(sourceNodeId, currentDepth);

                // Add to current path before recursing, remove after (backtracking)
                currentPath.add(sourceNodeId);
                traverseInboundReferences(refGroupId, refArtifactId, refVersion, sourceNodeId,
                        nodes, edges, expandedAt, inboundReferences, currentPath, cycleNodes,
                        currentDepth + 1, maxDepth, actualMaxDepth);
                currentPath.remove(sourceNodeId);
            }
        } catch (Exception e) {
            // Inbound references might not be accessible. Remember that, so re-expanding this node
            // does not retry the same failing lookup.
            inboundReferences.putIfAbsent(targetNodeId, Collections.emptyList());
        }
    }

    private List<ArtifactReferenceDto> loadOutboundReferences(String groupId, String artifactId,
            String version, String sourceNodeId, Map<String, List<ArtifactReferenceDto>> outboundReferences) {
        List<ArtifactReferenceDto> references = outboundReferences.get(sourceNodeId);
        if (references == null) {
            StoredArtifactVersionDto content = storage.getArtifactVersionContent(groupId, artifactId,
                    version);
            references = content.getReferences();
            if (references == null) {
                references = Collections.emptyList();
            }
            outboundReferences.put(sourceNodeId, references);
        }
        return references;
    }

    private List<ArtifactReferenceDto> loadInboundReferences(String groupId, String artifactId,
            String version, String targetNodeId, Map<String, List<ArtifactReferenceDto>> inboundReferences) {
        List<ArtifactReferenceDto> inboundRefs = inboundReferences.get(targetNodeId);
        if (inboundRefs == null) {
            inboundRefs = storage.getInboundArtifactReferences(groupId, artifactId, version);
            if (inboundRefs == null) {
                inboundRefs = Collections.emptyList();
            }
            // Inbound references point from other artifacts: only include those the caller may read
            inboundRefs = inboundRefs.stream()
                    .filter(ref -> searchAuthorizer.canReadArtifact(ref.getGroupId(), ref.getArtifactId()))
                    .toList();
            inboundReferences.put(targetNodeId, inboundRefs);
        }
        return inboundRefs;
    }

    /**
     * Checks for a cycle: the same artifact version appears in the current path (not just visited
     * globally). When it does, both nodes of the edge are marked as cycle nodes.
     */
    private static boolean markCycle(Set<String> currentPath, String nodeId, Set<String> cycleNodes,
            String firstNodeId, String secondNodeId) {
        boolean isCycle = currentPath.contains(nodeId);
        if (isCycle) {
            cycleNodes.add(firstNodeId);
            cycleNodes.add(secondNodeId);
        }
        return isCycle;
    }

    /**
     * Adds a graph node the first time this exact version is seen. When {@code lookUpMetadata} is
     * {@code false}, or the version metadata cannot be found, a placeholder node is added.
     */
    private void addNodeIfNew(List<ReferenceGraphNode> nodes, Map<String, Integer> expandedAt, String nodeId,
            String refGroupId, String refArtifactId, String refVersion, boolean isCycle,
            boolean lookUpMetadata) {
        if (expandedAt.containsKey(nodeId)) {
            return;
        }
        expandedAt.put(nodeId, Integer.MAX_VALUE);
        ArtifactVersionMetaDataDto refMetadata = lookUpMetadata
                ? findVersionMetaData(refGroupId, refArtifactId, refVersion) : null;
        if (refMetadata != null) {
            ReferenceGraphNode node = ReferenceGraphNode.builder()
                    .id(nodeId)
                    .groupId(refGroupId != null ? refGroupId : "default")
                    .artifactId(refArtifactId)
                    .version(refVersion)
                    .artifactType(refMetadata.getArtifactType())
                    .name(refMetadata.getName())
                    .isRoot(false)
                    .isCycleNode(isCycle)
                    .build();
            nodes.add(node);
        } else {
            ReferenceGraphNode node = ReferenceGraphNode.builder()
                    .id(nodeId)
                    .groupId(refGroupId != null ? refGroupId : "default")
                    .artifactId(refArtifactId)
                    .version(refVersion)
                    .isRoot(false)
                    .isCycleNode(isCycle)
                    .build();
            nodes.add(node);
        }
    }

    /**
     * Creates a unique node ID from group, artifact, and version.
     */
    private String createNodeId(String groupId, String artifactId, String version) {
        // TODO: Use io.apicurio.registry.model.GAV
        String group = (groupId != null) ? groupId : "default";
        return group + ":" + artifactId + ":" + version;
    }

    /**
     * @see io.apicurio.registry.rest.v3.GroupsResource#deleteArtifact(java.lang.String, java.lang.String)
     */
    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID, "1", MPK_ARTIFACT_ID})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public void deleteArtifact(String groupId, String artifactId) {
        if (!restConfig.isArtifactDeletionEnabled()) {
            throw new NotAllowedException("Artifact deletion operation is not enabled.", HttpMethod.GET,
                    (String[]) null);
        }

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);

        storage.deleteArtifact(new GroupId(groupId).getRawGroupIdWithNull(), artifactId);
    }

    /**
     * @see io.apicurio.registry.rest.v3.GroupsResource#getArtifactMetaData(java.lang.String,
     *      java.lang.String)
     */
    @Override
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Read)
    public ArtifactMetaData getArtifactMetaData(String groupId, String artifactId) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);

        ArtifactMetaDataDto dto = storage.getArtifactMetaData(new GroupId(groupId).getRawGroupIdWithNull(),
                artifactId);
        return V3ApiUtil.dtoToArtifactMetaData(dto);
    }

    /**
     * @see io.apicurio.registry.rest.v3.GroupsResource#updateArtifactMetaData(java.lang.String,
     *      java.lang.String, io.apicurio.registry.rest.v3.beans.EditableArtifactMetaData)
     */
    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID, "1", MPK_ARTIFACT_ID, "2", MPK_EDITABLE_METADATA})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public void updateArtifactMetaData(String groupId, String artifactId, EditableArtifactMetaData data) {
        ParameterValidationUtils.requireParameter("body", data);
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);

        String rawGroupId = new GroupId(groupId).getRawGroupIdWithNull();
        if (data.getOwner() != null) {
            if (data.getOwner().trim().isEmpty()) {
                throw new MissingRequiredParameterException("Owner cannot be empty");
            }
            // Cannot use @Authorized(AdminOrOwner) on the method: Write users must still update
            // non-owner metadata. Ownership changes require Admin or the current owner.
            ArtifactMetaDataDto currentMetaData = storage.getArtifactMetaData(rawGroupId, artifactId);
            ownershipTransferAuthorizer.authorizeOwnerChange(currentMetaData.getOwner(),
                    data.getOwner().trim());
        }

        EditableArtifactMetaDataDto dto = new EditableArtifactMetaDataDto();
        dto.setName(data.getName());
        dto.setDescription(data.getDescription());
        dto.setOwner(data.getOwner() != null ? data.getOwner().trim() : null);
        dto.setLabels(data.getLabels());
        storage.updateArtifactMetaData(rawGroupId, artifactId, dto);
    }

    @Override
    @Authorized(style = AuthorizedStyle.GroupOnly, level = AuthorizedLevel.Read)
    public GroupMetaData getGroupById(String groupId) {
        GroupMetaDataDto group = storage.getGroupMetaData(groupId);
        return V3ApiUtil.groupDtoToGroup(group);
    }

    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupOnly, level = AuthorizedLevel.Write)
    public void deleteGroupById(String groupId) {
        if (!restConfig.isGroupDeletionEnabled()) {
            throw new NotAllowedException("Group deletion operation is not enabled.", HttpMethod.GET,
                    (String[]) null);
        }

        accessGuard.requireWriteOnAllArtifacts(groupId);
        storage.deleteGroup(groupId);
    }

    /**
     * @see io.apicurio.registry.rest.v3.GroupsResource#updateGroupById(java.lang.String,
     *      io.apicurio.registry.rest.v3.beans.EditableGroupMetaData)
     */
    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupOnly, level = AuthorizedLevel.Write)
    public void updateGroupById(String groupId, EditableGroupMetaData data) {
        ParameterValidationUtils.requireParameter("body", data);
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);

        String rawGroupId = new GroupId(groupId).getRawGroupIdWithNull();
        if (data.getOwner() != null) {
            if (data.getOwner().trim().isEmpty()) {
                throw new MissingRequiredParameterException("Owner cannot be empty");
            }
            // Same rationale as updateArtifactMetaData: Write covers non-owner fields;
            // ownership transfer is Admin or current owner only.
            GroupMetaDataDto currentMetaData = storage.getGroupMetaData(rawGroupId);
            ownershipTransferAuthorizer.authorizeOwnerChange(currentMetaData.getOwner(),
                    data.getOwner().trim());
        }

        EditableGroupMetaDataDto dto = new EditableGroupMetaDataDto();
        dto.setDescription(data.getDescription());
        dto.setLabels(data.getLabels());
        dto.setOwner(data.getOwner() != null ? data.getOwner().trim() : null);
        storage.updateGroupMetaData(rawGroupId, dto);
    }

    @Override
    @Authorized(style = AuthorizedStyle.None, level = AuthorizedLevel.Read)
    public GroupSearchResults listGroups(BigInteger limit, BigInteger offset, SortOrder order,
            GroupSortBy orderby) {
        if (orderby == null) {
            orderby = GroupSortBy.groupId;
        }
        if (offset == null) {
            offset = BigInteger.valueOf(0);
        }
        if (limit == null) {
            limit = BigInteger.valueOf(20);
        }

        final OrderBy oBy = OrderBy.valueOf(orderby.name());
        final OrderDirection oDir = order == null || order == SortOrder.asc ? OrderDirection.asc
            : OrderDirection.desc;

        Set<SearchFilter> filters = Collections.emptySet();

        GroupSearchResultsDto resultsDto = searchAuthorizer.searchGroups(filters, oBy, oDir,
                normalizeOffset(offset), normalizeLimitUnbounded(limit));
        return searchResultPermissions.addTo(V3ApiUtil.dtoToSearchResults(resultsDto));
    }

    @Override
    @Audited
    @Authorized(style = AuthorizedStyle.None, level = AuthorizedLevel.Write)
    public GroupMetaData createGroup(CreateGroup data) {
        // Validate that the user is not trying to create the reserved "default" group
        if (new GroupId(data.getGroupId()).isDefaultGroup()) {
            throw new BadRequestException("The group name 'default' is reserved and cannot be used.");
        }
        // The group comes from the body, so per-resource authorization is checked here
        accessGuard.requireAccess(AuthorizedLevel.Write, AuthorizedResource.group(data.getGroupId()));

        GroupMetaDataDto.GroupMetaDataDtoBuilder group = GroupMetaDataDto.builder().groupId(data.getGroupId())
                .description(data.getDescription()).labels(data.getLabels());

        String user = securityIdentity.getPrincipal().getName();
        group.owner(user).createdOn(new Date().getTime());

        storage.createGroup(group.build());

        return V3ApiUtil.groupDtoToGroup(storage.getGroupMetaData(data.getGroupId()));
    }

    @Override
    @Authorized(style = AuthorizedStyle.GroupOnly, level = AuthorizedLevel.Read)
    public List<RuleType> listGroupRules(String groupId) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);

        return storage.getGroupRules(new GroupId(groupId).getRawGroupIdWithNull());
    }

    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID, "1", MPK_RULE})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupOnly, level = AuthorizedLevel.Write)
    public void createGroupRule(String groupId, CreateRule data) {
        ParameterValidationUtils.requireParameter("body", data);
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter("ruleType", data.getRuleType());
        ParameterValidationUtils.requireParameter("config", data.getConfig());

        if (data.getConfig() == null || data.getConfig().trim().isEmpty()) {
            throw new MissingRequiredParameterException("config");
        }
        ParameterValidationUtils.validateRuleConfig(data.getRuleType(), data.getConfig());

        if (new GroupId(groupId).isDefaultGroup()) {
            throw new NotAllowedException("Default group is not allowed");
        }

        RuleConfigurationDto config = new RuleConfigurationDto();
        config.setConfiguration(data.getConfig());

        if (!storage.isGroupExists(new GroupId(groupId).getRawGroupIdWithNull())) {
            throw new GroupNotFoundException(groupId);
        }

        storage.createGroupRule(new GroupId(groupId).getRawGroupIdWithNull(), data.getRuleType(), config);
    }

    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID, "1", MPK_RULE_TYPE, "2", MPK_RULE})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupOnly, level = AuthorizedLevel.Write)
    public Rule updateGroupRuleConfig(String groupId, RuleType ruleType, Rule data) {
        ParameterValidationUtils.requireParameter("body", data);
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter("ruleType", ruleType);
        ParameterValidationUtils.requireParameter("config", data.getConfig());

        if (data.getConfig() == null || data.getConfig().trim().isEmpty()) {
            throw new MissingRequiredParameterException("config");
        }
        ParameterValidationUtils.validateRuleConfig(ruleType, data.getConfig());

        RuleConfigurationDto dto = new RuleConfigurationDto(data.getConfig());
        storage.updateGroupRule(new GroupId(groupId).getRawGroupIdWithNull(), ruleType, dto);
        Rule rval = new Rule();
        rval.setRuleType(ruleType);
        rval.setConfig(data.getConfig());
        return rval;
    }

    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupOnly, level = AuthorizedLevel.Write)
    public void deleteGroupRules(String groupId) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);

        storage.deleteGroupRules(new GroupId(groupId).getRawGroupIdWithNull());
    }

    @Override
    @Authorized(style = AuthorizedStyle.GroupOnly, level = AuthorizedLevel.Read)
    public Rule getGroupRuleConfig(String groupId, RuleType ruleType) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter("ruleType", ruleType);

        RuleConfigurationDto dto = storage.getGroupRule(new GroupId(groupId).getRawGroupIdWithNull(),
                ruleType);
        Rule rval = new Rule();
        rval.setConfig(dto.getConfiguration());
        rval.setRuleType(ruleType);
        return rval;
    }

    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID, "1", MPK_RULE_TYPE})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupOnly, level = AuthorizedLevel.Write)
    public void deleteGroupRule(String groupId, RuleType rule) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter("rule", rule);

        storage.deleteGroupRule(new GroupId(groupId).getRawGroupIdWithNull(), rule);
    }

    /**
     * @see io.apicurio.registry.rest.v3.GroupsResource#listArtifactRules(java.lang.String, java.lang.String)
     */
    @Override
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Read)
    public List<RuleType> listArtifactRules(String groupId, String artifactId) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);

        return storage.getArtifactRules(new GroupId(groupId).getRawGroupIdWithNull(), artifactId);
    }

    /**
     * @see io.apicurio.registry.rest.v3.GroupsResource#createArtifactRule(String, String, CreateRule)
     */
    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID, "1", MPK_ARTIFACT_ID, "2", MPK_RULE})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public void createArtifactRule(String groupId, String artifactId, CreateRule data) {
        ParameterValidationUtils.requireParameter("body", data);
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter("ruleType", data.getRuleType());
        ParameterValidationUtils.requireParameter("config", data.getConfig());

        if (data.getConfig() == null || data.getConfig().trim().isEmpty()) {
            throw new MissingRequiredParameterException("config");
        }
        ParameterValidationUtils.validateRuleConfig(data.getRuleType(), data.getConfig());

        RuleConfigurationDto config = new RuleConfigurationDto();
        config.setConfiguration(data.getConfig());

        if (!storage.isArtifactExists(new GroupId(groupId).getRawGroupIdWithNull(), artifactId)) {
            throw new ArtifactNotFoundException(groupId, artifactId);
        }

        storage.createArtifactRule(new GroupId(groupId).getRawGroupIdWithNull(), artifactId,
                data.getRuleType(), config);
    }

    /**
     * @see io.apicurio.registry.rest.v3.GroupsResource#deleteArtifactRules(java.lang.String,
     *      java.lang.String)
     */
    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID, "1", MPK_ARTIFACT_ID})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public void deleteArtifactRules(String groupId, String artifactId) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);

        storage.deleteArtifactRules(new GroupId(groupId).getRawGroupIdWithNull(), artifactId);
    }

    /**
     * @see io.apicurio.registry.rest.v3.GroupsResource#getArtifactRuleConfig(java.lang.String,
     *      java.lang.String, io.apicurio.registry.types.RuleType)
     */
    @Override
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Read)
    public Rule getArtifactRuleConfig(String groupId, String artifactId, RuleType ruleType) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter("ruleType", ruleType);

        RuleConfigurationDto dto = storage.getArtifactRule(new GroupId(groupId).getRawGroupIdWithNull(),
                artifactId, ruleType);
        Rule rval = new Rule();
        rval.setConfig(dto.getConfiguration());
        rval.setRuleType(ruleType);
        return rval;
    }

    /**
     * @see io.apicurio.registry.rest.v3.GroupsResource#updateArtifactRuleConfig(String, String, RuleType,
     *      Rule)
     */
    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID, "1", MPK_ARTIFACT_ID, "2", MPK_RULE_TYPE, "3",
            MPK_RULE})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public Rule updateArtifactRuleConfig(String groupId, String artifactId, RuleType ruleType, Rule data) {
        ParameterValidationUtils.requireParameter("body", data);
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter("ruleType", ruleType);
        ParameterValidationUtils.requireParameter("config", data.getConfig());

        if (data.getConfig() == null || data.getConfig().trim().isEmpty()) {
            throw new MissingRequiredParameterException("config");
        }
        ParameterValidationUtils.validateRuleConfig(ruleType, data.getConfig());

        RuleConfigurationDto dto = new RuleConfigurationDto(data.getConfig());
        storage.updateArtifactRule(new GroupId(groupId).getRawGroupIdWithNull(), artifactId, ruleType, dto);
        Rule rval = new Rule();
        rval.setRuleType(ruleType);
        rval.setConfig(data.getConfig());
        return rval;
    }

    /**
     * @see io.apicurio.registry.rest.v3.GroupsResource#deleteArtifactRule(java.lang.String, java.lang.String,
     *      io.apicurio.registry.types.RuleType)
     */
    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID, "1", MPK_ARTIFACT_ID, "2", MPK_RULE_TYPE})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public void deleteArtifactRule(String groupId, String artifactId, RuleType rule) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter("rule", rule);

        storage.deleteArtifactRule(new GroupId(groupId).getRawGroupIdWithNull(), artifactId, rule);
    }

    /**
     * @see io.apicurio.registry.rest.v3.GroupsResource#getArtifactVersionContent(java.lang.String,
     *      java.lang.String, java.lang.String, io.apicurio.registry.rest.v3.beans.HandleReferencesType)
     */
    @Override
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Read)
    public Response getArtifactVersionContent(String groupId, String artifactId, String versionExpression,
            HandleReferencesType references, Boolean canonical) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter("versionExpression", versionExpression);

        if (references == null) {
            java.util.Optional<String> configuredDefault = restConfig.getDefaultReferenceHandling();
            if (configuredDefault.isPresent() && !configuredDefault.orElseThrow().trim().isEmpty()) {
                references = HandleReferencesType.fromValue(configuredDefault.orElseThrow());
            } else {
                references = HandleReferencesType.PRESERVE;
            }
        }

        var gav = VersionExpressionParser.parse(new GA(groupId, artifactId), versionExpression,
                (ga, branchId) -> storage.getBranchTip(ga, branchId, RetrievalBehavior.SKIP_DISABLED_LATEST));

        ArtifactVersionMetaDataDto metaData = storage.getArtifactVersionMetaData(gav.getRawGroupIdWithNull(),
                gav.getRawArtifactId(), gav.getRawVersionId());
        if (VersionState.DISABLED.equals(metaData.getState())) {
            throw new VersionNotFoundException(groupId, artifactId, versionExpression);
        }

        final var artifactCell = cellWithLoader(() -> storage.getArtifactVersionContent(
                gav.getRawGroupIdWithNull(), gav.getRawArtifactId(), gav.getRawVersionId()));

        if (ContentTypes.isEmptyContentType(artifactCell.get().getContentType())) {
            throw new ContentNotFoundException(artifactCell.get().getContentId());
        }

        TypedContent contentToReturn = TypedContent.create(artifactCell.get().getContent(), artifactCell.get().getContentType());
        contentToReturn = handleContentReferences(references, metaData.getArtifactType(), contentToReturn,
                artifactCell.get().getReferences());

        String ext = ContentTypes.getFileExtension(contentToReturn.getContentType());
        String filename = artifactId + ext;

        if (Boolean.TRUE.equals(canonical)) {
            Map<String, TypedContent> resolvedReferences = ReferenceResolution
                    .recursivelyResolveReferences(artifactCell.get().getReferences(),
                            accessGuard.referenceLoader());
            contentToReturn = contentUtils.canonicalizeContent(metaData.getArtifactType(),
                    contentToReturn, resolvedReferences);
        }

        // After the references are checked, so that a matching ETag cannot answer 304 to a caller who may not
        // read them
        caching(
                VersionContentCacheStrategy.builder()
                        .contentId(metaData.getContentId())
                        .references(references)
                        .referenceTreeContentIds(() -> recursivelyResolveReferenceContentIds(artifactCell.get(),
                                this::loadReferencedVersion))
                        .versionExpression(versionExpression)
                        .versionState(metaData.getState())
                        .build()
        ).prepare();

        var builder = Response.ok().entity(contentToReturn.getContent())
                .type(contentToReturn.getContentType())
                .header(HttpHeaders.CONTENT_DISPOSITION, buildContentDisposition(filename));

        checkIfDeprecated(metaData::getState, groupId, artifactId, versionExpression, builder);
        return builder.build();
    }

    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID, "1", MPK_ARTIFACT_ID, "2", MPK_VERSION})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public void updateArtifactVersionContent(String groupId, String artifactId, String versionExpression,
            VersionContent data) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter("versionExpression", versionExpression);

        if (!restConfig.isArtifactVersionMutabilityEnabled()) {
            throw new NotAllowedException("Artifact version content update operation is not enabled.",
                    HttpMethod.GET, (String[]) null);
        }

        // Resolve the GAV info (only look for DRAFT versions)
        var gav = VersionExpressionParser.parse(new GA(groupId, artifactId), versionExpression,
                (ga, branchId) -> storage.getBranchTip(ga, branchId, RetrievalBehavior.ALL_STATES));

        // Ensure the artifact version is in DRAFT status
        ArtifactVersionMetaDataDto vmd = storage.getArtifactVersionMetaData(gav.getRawGroupIdWithNull(),
                gav.getRawArtifactId(), gav.getRawVersionId());
        if (vmd.getState() != VersionState.DRAFT) {
            throw new ConflictException(
                    "Requested artifact version is not in DRAFT state.  Update disallowed.");
        }

        // Check if the artifact type allows empty content
        String artifactType = vmd.getArtifactType();
        ArtifactTypeUtilProvider artifactTypeProvider = factory.getArtifactTypeProvider(artifactType);
        boolean isEmptyContent = artifactTypeProvider.getContentTypes().isEmpty();
        ContentHandle content = ContentHandle.create(resolveContent(data));

        if (isEmptyContent) {
            // TODO fail the request if content is sent to an artifact that requires empty content??
            data.setContent("");
            data.setContentType(ContentTypes.APPLICATION_EMPTY);
        } else {
            if (content.bytes().length == 0) {
                throw new BadRequestException(EMPTY_CONTENT_ERROR_MESSAGE);
            }
            ArtifactIdBinding.verify(artifactTypeProvider, gav.getRawArtifactId(), content);
        }

        // Transform the given references into dtos
        final List<ArtifactReferenceDto> referencesAsDtos = toReferenceDtos(data.getReferences());

        // Create the content wrapper dto
        ContentWrapperDto contentDto = ContentWrapperDto.builder().contentType(data.getContentType())
                .content(content).references(referencesAsDtos).build();

        // Now ask the storage to update the content
        storage.updateArtifactVersionContent(gav.getRawGroupIdWithNull(), gav.getRawArtifactId(),
                gav.getRawVersionId(), vmd.getArtifactType(), contentDto);
    }

    /**
     * @see io.apicurio.registry.rest.v3.GroupsResource#deleteArtifactVersion(java.lang.String,
     *      java.lang.String, java.lang.String)
     */
    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID, "1", MPK_ARTIFACT_ID, "2", MPK_VERSION})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public void deleteArtifactVersion(String groupId, String artifactId, String version) {
        if (!restConfig.isArtifactVersionDeletionEnabled()) {
            throw new NotAllowedException("Artifact version deletion operation is not enabled.",
                    HttpMethod.GET, (String[]) null);
        }

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter(VERSION_PARAM, version);

        var gav = VersionExpressionParser.parse(new GA(groupId, artifactId), version,
                (ga, branchId) -> storage.getBranchTip(ga, branchId, RetrievalBehavior.ALL_STATES));

        storage.deleteArtifactVersion(gav.getRawGroupIdWithNull(), gav.getRawArtifactId(),
                gav.getRawVersionId());
    }

    /**
     * @see io.apicurio.registry.rest.v3.GroupsResource#getArtifactVersionMetaData(java.lang.String,
     *      java.lang.String, java.lang.String)
     */
    @Override
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Read)
    public VersionMetaData getArtifactVersionMetaData(String groupId, String artifactId, String version) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter(VERSION_PARAM, version);

        var gav = VersionExpressionParser.parse(new GA(groupId, artifactId), version,
                (ga, branchId) -> storage.getBranchTip(ga, branchId, RetrievalBehavior.SKIP_DISABLED_LATEST));

        ArtifactVersionMetaDataDto dto = storage.getArtifactVersionMetaData(gav.getRawGroupIdWithNull(),
                gav.getRawArtifactId(), gav.getRawVersionId());
        return V3ApiUtil.dtoToVersionMetaData(dto);
    }

    /**
     * @see io.apicurio.registry.rest.v3.GroupsResource#updateArtifactVersionMetaData(java.lang.String,
     *      java.lang.String, java.lang.String, io.apicurio.registry.rest.v3.beans.EditableVersionMetaData)
     */
    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID, "1", MPK_ARTIFACT_ID, "2", MPK_VERSION, "3",
            MPK_EDITABLE_METADATA})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public void updateArtifactVersionMetaData(String groupId, String artifactId, String versionExpression,
            EditableVersionMetaData data) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter("versionExpression", versionExpression);

        var gav = VersionExpressionParser.parse(new GA(groupId, artifactId), versionExpression,
                (ga, branchId) -> storage.getBranchTip(ga, branchId, RetrievalBehavior.SKIP_DISABLED_LATEST));

        EditableVersionMetaDataDto dto = new EditableVersionMetaDataDto();
        dto.setName(data.getName());
        dto.setDescription(data.getDescription());
        dto.setLabels(data.getLabels());
        storage.updateArtifactVersionMetaData(gav.getRawGroupIdWithNull(), gav.getRawArtifactId(),
                gav.getRawVersionId(), dto);
    }

    @Override
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Read)
    public WrappedVersionState getArtifactVersionState(String groupId, String artifactId,
            String versionExpression) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter(VERSION_PARAM, versionExpression);

        var gav = VersionExpressionParser.parse(new GA(groupId, artifactId), versionExpression,
                (ga, branchId) -> storage.getBranchTip(ga, branchId, RetrievalBehavior.ALL_STATES));

        VersionState state = storage.getArtifactVersionState(gav.getRawGroupIdWithNull(),
                gav.getRawArtifactId(), gav.getRawVersionId());
        return WrappedVersionState.builder().state(state).build();
    }

    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID, "1", MPK_ARTIFACT_ID, "2", MPK_VERSION, "3", "dryRun"})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write, dryRunParam = 3)
    public void updateArtifactVersionState(String groupId, String artifactId, String versionExpression,
            Boolean dryRun, WrappedVersionState data) {
        ParameterValidationUtils.requireParameter("body", data);
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter("versionExpression", versionExpression);
        ParameterValidationUtils.requireParameter("body.state", data.getState());

        if (data.getState() == VersionState.DRAFT) {
            throw new BadRequestException("Illegal state transition: cannot transition to DRAFT state.");
        }

        var gav = VersionExpressionParser.parse(new GA(groupId, artifactId), versionExpression,
                (ga, branchId) -> storage.getBranchTip(ga, branchId, RetrievalBehavior.ALL_STATES));

        // Get current state.
        VersionState currentState = storage.getArtifactVersionState(gav.getRawGroupIdWithNull(),
                gav.getRawArtifactId(), gav.getRawVersionId());

        // If the current state is the same as the new state, do nothing.
        if (currentState == data.getState()) {
            return;
        }

        List<Runnable> afterPublish = List.of();
        // If the current state is DRAFT, apply rules.
        if (currentState == VersionState.DRAFT) {
            VersionMetaData vmd = getArtifactVersionMetaData(gav.getRawGroupIdWithDefaultString(),
                    gav.getRawArtifactId(), gav.getRawVersionId());
            StoredArtifactVersionDto artifact = storage.getArtifactVersionContent(gav.getRawGroupIdWithNull(),
                    gav.getRawArtifactId(), gav.getRawVersionId());
            final Map<String, TypedContent> resolvedReferences = ReferenceResolution
                    .recursivelyResolveReferences(artifact.getReferences(), accessGuard.referenceLoader());
            final List<ArtifactReference> references = V3ApiUtil
                    .referenceDtosToReferences(artifact.getReferences());

            // Drafts written before the artifact ID rule was checked on draft updates are caught here.
            ArtifactIdBinding.verify(factory.getArtifactTypeProvider(vmd.getArtifactType()), gav.getRawArtifactId(),
                    artifact.getContent());
            TypedContent typedContent = TypedContent.create(artifact.getContent(), artifact.getContentType());
            // The draft is not DISABLED, so it is among the enabled versions: exclude it, so it is not
            // compared with itself.
            List<Long> existingContentIds = new ArrayList<>(storage.getEnabledArtifactContentIds(
                    gav.getRawGroupIdWithNull(), gav.getRawArtifactId()));
            existingContentIds.removeIf(id -> id.equals(artifact.getContentId()));
            rulesService.applyRules(storage, gav.getRawGroupIdWithNull(), gav.getRawArtifactId(),
                    gav.getRawVersionId(), vmd.getArtifactType(), typedContent, new LazyContentList(storage, existingContentIds),
                    references, resolvedReferences);
            if (data.getState() != VersionState.DISABLED) {
                afterPublish = beforePublish(new VersionWriteContext(VersionWriteContext.Operation.PUBLISH_DRAFT,
                        storage, gav, vmd.getArtifactType(), securityIdentity.getPrincipal().getName()),
                        typedContent);
            }
        }

        // Now update the state.
        storage.updateArtifactVersionState(gav.getRawGroupIdWithNull(), gav.getRawArtifactId(),
                gav.getRawVersionId(), data.getState(), dryRun != null && dryRun);
        if (!Boolean.TRUE.equals(dryRun)) {
            afterPublish.forEach(Runnable::run);
        }
    }

    /**
     * @see io.apicurio.registry.rest.v3.GroupsResource#addArtifactVersionComment(java.lang.String,
     *      java.lang.String, java.lang.String, io.apicurio.registry.rest.v3.beans.NewComment)
     */
    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID, "1", MPK_ARTIFACT_ID, "2", MPK_VERSION})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public Comment addArtifactVersionComment(String groupId, String artifactId, String versionExpression,
            NewComment data) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter("versionExpression", versionExpression);

        var gav = VersionExpressionParser.parse(new GA(groupId, artifactId), versionExpression,
                (ga, branchId) -> storage.getBranchTip(ga, branchId, RetrievalBehavior.ALL_STATES));

        CommentDto newComment = storage.createArtifactVersionComment(gav.getRawGroupIdWithNull(),
                gav.getRawArtifactId(), gav.getRawVersionId(), data.getValue());
        return V3ApiUtil.commentDtoToComment(newComment);
    }

    /**
     * @see io.apicurio.registry.rest.v3.GroupsResource#deleteArtifactVersionComment(java.lang.String,
     *      java.lang.String, java.lang.String, java.lang.String)
     */
    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID, "1", MPK_ARTIFACT_ID, "2", MPK_VERSION, "3",
            "comment_id"})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public void deleteArtifactVersionComment(String groupId, String artifactId, String versionExpression,
            String commentId) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter("versionExpression", versionExpression);
        ParameterValidationUtils.requireParameter("commentId", commentId);

        var gav = VersionExpressionParser.parse(new GA(groupId, artifactId), versionExpression,
                (ga, branchId) -> storage.getBranchTip(ga, branchId, RetrievalBehavior.ALL_STATES));

        storage.deleteArtifactVersionComment(gav.getRawGroupIdWithNull(), gav.getRawArtifactId(),
                gav.getRawVersionId(), commentId);
    }

    /**
     * @see io.apicurio.registry.rest.v3.GroupsResource#getArtifactVersionComments(java.lang.String,
     *      java.lang.String, java.lang.String)
     */
    @Override
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Read)
    public List<Comment> getArtifactVersionComments(String groupId, String artifactId, String version) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter(VERSION_PARAM, version);

        var gav = VersionExpressionParser.parse(new GA(groupId, artifactId), version,
                (ga, branchId) -> storage.getBranchTip(ga, branchId, RetrievalBehavior.ALL_STATES));

        return storage.getArtifactVersionComments(gav.getRawGroupIdWithNull(), gav.getRawArtifactId(),
                gav.getRawVersionId()).stream().map(V3ApiUtil::commentDtoToComment).collect(toList());
    }

    /**
     * @see io.apicurio.registry.rest.v3.GroupsResource#updateArtifactVersionComment(java.lang.String,
     *      java.lang.String, java.lang.String, java.lang.String,
     *      io.apicurio.registry.rest.v3.beans.NewComment)
     */
    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID, "1", MPK_ARTIFACT_ID, "2", MPK_VERSION, "3",
            "comment_id"})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public void updateArtifactVersionComment(String groupId, String artifactId, String versionExpression,
            String commentId, NewComment data) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter("versionExpression", versionExpression);
        ParameterValidationUtils.requireParameter("commentId", commentId);
        ParameterValidationUtils.requireParameter("value", data.getValue());

        var gav = VersionExpressionParser.parse(new GA(groupId, artifactId), versionExpression,
                (ga, branchId) -> storage.getBranchTip(ga, branchId, RetrievalBehavior.ALL_STATES));

        storage.updateArtifactVersionComment(gav.getRawGroupIdWithNull(), gav.getRawArtifactId(),
                gav.getRawVersionId(), commentId, data.getValue());
    }

    @Override
    @Authorized(style = AuthorizedStyle.GroupOnly, level = AuthorizedLevel.Read)
    public ArtifactSearchResults listArtifactsInGroup(String groupId, BigInteger limit, BigInteger offset,
            SortOrder order, ArtifactSortBy orderby, Boolean skipCount) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);

        if (orderby == null) {
            orderby = ArtifactSortBy.name;
        }
        if (offset == null) {
            offset = BigInteger.valueOf(0);
        }
        if (limit == null) {
            limit = BigInteger.valueOf(20);
        }

        final OrderBy oBy = OrderBy.valueOf(orderby.name());
        final OrderDirection oDir = order == null || order == SortOrder.asc ? OrderDirection.asc
            : OrderDirection.desc;

        Set<SearchFilter> filters = new HashSet<>();
        filters.add(SearchFilter.ofGroupId(new GroupId(groupId).getRawGroupIdWithNull()));

        ArtifactSearchResultsDto resultsDto = searchAuthorizer.searchArtifacts(filters, oBy, oDir,
                normalizeOffset(offset), normalizeLimitUnbounded(limit), skipCount != null && skipCount);
        return searchResultPermissions.addTo(V3ApiUtil.dtoToSearchResults(resultsDto));
    }

    /**
     * @see io.apicurio.registry.rest.v3.GroupsResource#deleteArtifactsInGroup(java.lang.String)
     */
    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupOnly, level = AuthorizedLevel.Write)
    public void deleteArtifactsInGroup(String groupId) {
        if (!restConfig.isArtifactDeletionEnabled()) {
            throw new NotAllowedException("Artifact deletion operation is not enabled.", HttpMethod.GET,
                    (String[]) null);
        }

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);

        accessGuard.requireWriteOnAllArtifacts(groupId);
        storage.deleteArtifacts(new GroupId(groupId).getRawGroupIdWithNull());
    }

    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID, "1", MPK_IF_EXISTS, "2", MPK_CANONICAL, "3", "dryRun"})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupOnly, level = AuthorizedLevel.Write, dryRunParam = 3)
    public CreateArtifactResponse createArtifact(String groupId, IfArtifactExists ifExists, Boolean canonical,
            Boolean dryRun, CreateArtifact data) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter("body", data);
        validateCreateArtifactData(data);

        if (!ArtifactIdValidator.isGroupIdAllowed(groupId)) {
            throw new InvalidGroupIdException(ArtifactIdValidator.GROUP_ID_ERROR_MESSAGE);
        }

        // TODO Mitigation for MITM attacks, verify that the artifact is the expected one
        // if (xRegistryContentHash != null) {
        // String calculatedSha = null;
        // try {
        // RegistryHashAlgorithm algorithm = (xRegistryHashAlgorithm == null) ? RegistryHashAlgorithm.SHA256 :
        // RegistryHashAlgorithm.valueOf(xRegistryHashAlgorithm);
        // switch (algorithm) {
        // case MD5:
        // calculatedSha = Hashing.md5().hashString(content.content(), StandardCharsets.UTF_8).toString();
        // break;
        // case SHA256:
        // calculatedSha = Hashing.sha256().hashString(content.content(), StandardCharsets.UTF_8).toString();
        // break;
        // }
        // } catch (Exception e) {
        // throw new BadRequestException("Requested hash algorithm not supported");
        // }
        //
        // if (!calculatedSha.equals(xRegistryContentHash.trim())) {
        // throw new BadRequestException("Provided Artifact Hash doesn't match with the content");
        // }
        // }

        final boolean fcanonical = canonical == null ? Boolean.FALSE : canonical;
        String artifactId = data.getArtifactId();
        final String contentType = getContentType(data);
        final ContentHandle content = getContent(data);
        final List<ArtifactReference> references = getReferences(data);

        // If a first version is included, the content must not be empty (unless content is not
        // required for the artifact type).
        requireFirstVersionContent(data, contentType, content);

        try {
            TypedContent typedContent = TypedContent.create(content, contentType);

            String artifactType = ArtifactTypeUtil.determineArtifactType(typedContent, data.getArtifactType(), factory);

            // Some types (e.g. SKILL) bind the artifact ID to the name declared in the content
            artifactId = ArtifactIdBinding.resolve(factory.getArtifactTypeProvider(artifactType), artifactId, content);
            if (artifactId == null || artifactId.trim().isEmpty()) {
                artifactId = idGenerator.generate();
            } else if (!ArtifactIdValidator.isArtifactIdAllowed(artifactId)) {
                throw new InvalidArtifactIdException(ArtifactIdValidator.ARTIFACT_ID_ERROR_MESSAGE);
            }

            final String owner = securityIdentity.getPrincipal().getName();

            // The interceptor checked the group; grants must also allow writing this artifact name,
            // or an artifact-level deny could be bypassed by creating the artifact (and owning it)
            accessGuard.requireGrantsAccess(AuthorizedLevel.Write, AuthorizedResource.artifact(groupId, artifactId));

            // An existing artifact is handled by ifExists, which checks artifact-level access before running
            // the write hooks. Running the CREATE_ARTIFACT hooks first would let them write (e.g. register
            // extracted schemas) on behalf of a caller who may not own the artifact. The catch below still
            // covers an artifact created concurrently after this check.
            if (storage.isArtifactExists(new GroupId(groupId).getRawGroupIdWithNull(), artifactId)) {
                return handleIfExists(groupId, artifactId, ifExists, data.getFirstVersion(), fcanonical, dryRun);
            }

            // Let write hooks (e.g. embedded schema extraction) rewrite the content
            final VersionWriteContext writeContext = new VersionWriteContext(
                    VersionWriteContext.Operation.CREATE_ARTIFACT, storage, new GA(groupId, artifactId),
                    artifactType, owner);
            ContentHandle effectiveContent = content;
            String effectiveContentType = contentType;
            List<ArtifactReferenceDto> autoReferences = new ArrayList<>();
            HookPlan hookPlan = null;
            if (content != null) {
                hookPlan = planContent(writeContext, content, contentType, toReferenceDtos(references));
                if (hookPlan.content() != null) {
                    effectiveContent = hookPlan.content().getContent();
                    effectiveContentType = hookPlan.content().getContentType();
                    autoReferences.addAll(hookPlan.content().getReferences());
                }
            }

            // Create the artifact (with optional first version)
            EditableArtifactMetaDataDto artifactMetaData = EditableArtifactMetaDataDto.builder()
                    .description(data.getDescription()).name(data.getName()).labels(data.getLabels()).build();
            String firstVersion = null;
            ContentWrapperDto firstVersionContent = null;
            EditableVersionMetaDataDto firstVersionMetaData = null;
            List<String> firstVersionBranches = null;
            boolean firstVersionIsDraft = false;
            List<Runnable> afterPublish = List.of();
            if (data.getFirstVersion() != null) {
                // Convert references to DTOs and merge with auto-extracted references
                final List<ArtifactReferenceDto> referencesAsDtos = toReferenceDtos(references);
                referencesAsDtos.addAll(autoReferences);
                final List<ArtifactReferenceDto> autoMatched = Boolean.TRUE.equals(
                        data.getFirstVersion().getAutoReferences())
                        ? autoMatchReferences(groupId, artifactType, effectiveContent, effectiveContentType,
                                referencesAsDtos)
                        : List.of();
                referencesAsDtos.addAll(autoMatched);

                firstVersion = data.getFirstVersion().getVersion();
                firstVersionContent = ContentWrapperDto.builder().content(effectiveContent).contentType(effectiveContentType)
                        .references(referencesAsDtos).build();
                firstVersionMetaData = EditableVersionMetaDataDto.builder()
                        .description(data.getFirstVersion().getDescription())
                        .name(data.getFirstVersion().getName())
                        .labels(inlineFieldTagService.withInlineTags(artifactType, effectiveContent,
                                data.getFirstVersion().getLabels()))
                        .build();
                firstVersionBranches = data.getFirstVersion().getBranches();
                firstVersionIsDraft = data.getFirstVersion().getIsDraft() != null
                        && data.getFirstVersion().getIsDraft();

                // Try to resolve the references; a reference a hook planned but hasn't committed yet is
                // seen through the plan rather than storage, which doesn't have it until commit() runs.
                Function<ArtifactReferenceDto, ContentWrapperDto> loader = hookPlan == null
                        ? accessGuard.referenceLoader() : hookPlan.loader(accessGuard.referenceLoader());
                final Map<String, TypedContent> resolvedReferences = ReferenceResolution
                        .recursivelyResolveReferences(referencesAsDtos, loader);

                // Apply any configured rules unless it is a DRAFT version (unless draft production mode is enabled)
                TypedContent effectiveTypedContent = TypedContent.create(effectiveContent, effectiveContentType);
                if (!firstVersionIsDraft || restConfig.isDraftProductionModeEnabled()) {
                    // A first version without an explicit id is stored as "1".
                    rulesService.applyRulesForNewVersion(new GroupId(groupId).getRawGroupIdWithNull(), artifactId,
                            firstVersion != null ? firstVersion : "1", artifactType, effectiveTypedContent,
                            RuleApplicationType.CREATE,
                            V3ApiUtil.referenceDtosToReferences(referencesAsDtos), resolvedReferences);
                }
                // Let write hooks inspect the content BEFORE the artifact is persisted, so a hook
                // rejection (e.g. a malformed 'x-agent-card' extension) fails this write exactly like
                // any other content validation failure, rather than leaving a persisted artifact behind.
                if (!firstVersionIsDraft) {
                    afterPublish = beforePublish(writeContext, effectiveTypedContent);
                }
            }

            // Commit whatever a hook planned (e.g. register an extracted schema) only now that rules
            // and beforePublish have passed, and never on a dry run: a predicted coordinate a hook
            // reserved must not be written if the artifact itself is about to be rejected or not persisted.
            if (hookPlan != null && isNotDryRun(dryRun)) {
                hookPlan.commit();
            }

            Pair<ArtifactMetaDataDto, ArtifactVersionMetaDataDto> storageResult = storage.createArtifact(
                    new GroupId(groupId).getRawGroupIdWithNull(), artifactId, artifactType, artifactMetaData,
                    firstVersion, firstVersionContent, firstVersionMetaData,
                    firstVersionBranches, firstVersionIsDraft, dryRun != null && dryRun, owner);

            if (isNotDryRun(dryRun)) {
                afterPublish.forEach(Runnable::run);
            }

            // Now return both the artifact metadata and (if available) the version metadata
            CreateArtifactResponse rval = CreateArtifactResponse.builder()
                    .artifact(V3ApiUtil.dtoToArtifactMetaData(storageResult.getLeft())).build();
            if (storageResult.getRight() != null) {
                rval.setVersion(V3ApiUtil.dtoToVersionMetaData(storageResult.getRight()));
            }

            return rval;
        } catch (ArtifactAlreadyExistsException ex) {
            return handleIfExists(groupId, artifactId, ifExists, data.getFirstVersion(), fcanonical, dryRun);
        }
    }

    private void validateCreateArtifactData(CreateArtifact data) {
        if (data.getFirstVersion() != null) {
            if (isFirstVersionContentRequired(data)) {
                ParameterValidationUtils.requireParameter("body.firstVersion.content", data.getFirstVersion().getContent());
                ParameterValidationUtils.requireParameter("body.firstVersion.content.content",
                        data.getFirstVersion().getContent().getContent());
                ParameterValidationUtils.requireParameter("body.firstVersion.content.contentType",
                        data.getFirstVersion().getContent().getContentType());
            } else {
                applyEmptyFirstVersionContent(data);
            }
            if (data.getFirstVersion().getBranches() == null) {
                data.getFirstVersion().setBranches(Collections.emptyList());
            }
        } else {
            ParameterValidationUtils.requireParameter("body.artifactType", data.getArtifactType());
        }
    }

    private boolean isFirstVersionContentRequired(CreateArtifact data) {
        if (data.getArtifactType() == null) {
            return true;
        }
        if (!factory.getAllArtifactTypes().contains(data.getArtifactType())) {
            throw new InvalidArtifactTypeException("Invalid or unknown artifact type: " + data.getArtifactType());
        }
        Set<String> contentTypes = factory.getArtifactTypeProvider(data.getArtifactType()).getContentTypes();
        return !contentTypes.isEmpty();
    }

    private static void applyEmptyFirstVersionContent(CreateArtifact data) {
        if (data.getFirstVersion().getContent() == null) {
            data.getFirstVersion().setContent(new VersionContent());
        }
        if (data.getFirstVersion().getContent().getContent() == null) {
            data.getFirstVersion().getContent().setContent("");
        }
        if (data.getFirstVersion().getContent().getContentType() == null) {
            data.getFirstVersion().getContent().setContentType(ContentTypes.APPLICATION_EMPTY);
        }
        ParameterValidationUtils.requireParameterValue("body.firstVersion.content.contentType", ContentTypes.APPLICATION_EMPTY,
                data.getFirstVersion().getContent().getContentType());
    }

    private static void requireFirstVersionContent(CreateArtifact data, String contentType, ContentHandle content) {
        if (data.getFirstVersion() != null) {
            final boolean isEmptyContent = ContentTypes.isEmptyContentType(contentType);
            if (!isEmptyContent) {
                if (content == null || content.bytes().length == 0) {
                    throw new BadRequestException(EMPTY_CONTENT_ERROR_MESSAGE);
                }
            }
        }
    }

    @Override
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Read)
    public VersionSearchResults listArtifactVersions(String groupId, String artifactId, BigInteger offset,
            BigInteger limit, SortOrder order, VersionSortBy orderby, Boolean skipCount) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        if (orderby == null) {
            orderby = VersionSortBy.createdOn;
        }
        if (offset == null) {
            offset = BigInteger.valueOf(0);
        }
        if (limit == null) {
            limit = BigInteger.valueOf(20);
        }

        GroupId gid = new GroupId(groupId);

        // This will result in a 404 if the artifact does not exist.
        storage.getArtifactMetaData(gid.getRawGroupIdWithNull(), artifactId);

        final OrderBy oBy = OrderBy.valueOf(orderby.name());
        final OrderDirection oDir = order == null || order == SortOrder.asc ? OrderDirection.asc
            : OrderDirection.desc;

        Set<SearchFilter> filters = Set.of(
                SearchFilter.ofGroupId(new GroupId(groupId).getRawGroupIdWithNull()),
                SearchFilter.ofArtifactId(artifactId));
        VersionSearchResultsDto resultsDto = searchAuthorizer.searchVersions(filters, oBy, oDir,
                normalizeOffset(offset), normalizeLimitUnbounded(limit), skipCount != null && skipCount);
        return searchResultPermissions.addTo(V3ApiUtil.dtoToSearchResults(resultsDto));
    }

    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID, "1", MPK_ARTIFACT_ID, "2", "dryRun"})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write, dryRunParam = 2)
    public VersionMetaData createArtifactVersion(String groupId, String artifactId, Boolean dryRun,
            CreateVersion data) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter("body", data);

        String artifactType = lookupArtifactType(groupId, artifactId);
        ArtifactTypeUtilProvider artifactTypeProvider = factory.getArtifactTypeProvider(artifactType);
        boolean isEmptyContent = artifactTypeProvider.getContentTypes().isEmpty();
        if (!isEmptyContent) {
            ParameterValidationUtils.requireParameter("body.content", data.getContent());
            ParameterValidationUtils.requireParameter("body.content.content", data.getContent().getContent());
            ParameterValidationUtils.requireParameter("body.content.contentType", data.getContent().getContentType());
        } else {
            defaultToEmptyContent(data);
        }

        ContentHandle content = ContentHandle.create(resolveContent(data.getContent()));
        if (!isEmptyContent && content.bytes().length == 0) {
            throw new BadRequestException(EMPTY_CONTENT_ERROR_MESSAGE);
        }
        String ct = data.getContent().getContentType();
        boolean isDraft = data.getIsDraft() != null && data.getIsDraft();
        ArtifactIdBinding.verify(artifactTypeProvider, artifactId, content);

        final String owner = securityIdentity.getPrincipal().getName();

        // Let write hooks (e.g. embedded schema extraction) rewrite the content
        final VersionWriteContext writeContext = new VersionWriteContext(
                VersionWriteContext.Operation.CREATE_VERSION, storage, new GA(groupId, artifactId),
                artifactType, owner);
        ContentHandle effectiveContent = content;
        String effectiveContentType = ct;
        List<ArtifactReferenceDto> autoReferences = new ArrayList<>();
        HookPlan hookPlan = planContent(writeContext, content, ct, toReferenceDtos(data.getContent().getReferences()));
        if (hookPlan.content() != null) {
            effectiveContent = hookPlan.content().getContent();
            effectiveContentType = hookPlan.content().getContentType();
            autoReferences.addAll(hookPlan.content().getReferences());
        }

        // Transform the given references into dtos and merge with auto-extracted references
        final List<ArtifactReferenceDto> referencesAsDtos = toReferenceDtos(
                data.getContent().getReferences());
        referencesAsDtos.addAll(autoReferences);
        final List<ArtifactReferenceDto> autoMatched = Boolean.TRUE.equals(data.getAutoReferences())
                ? autoMatchReferences(groupId, artifactType, effectiveContent, effectiveContentType,
                        referencesAsDtos)
                : List.of();
        referencesAsDtos.addAll(autoMatched);

        // Apply rules unless the version is DRAFT (unless draft production mode is enabled)
        if (!isDraft || restConfig.isDraftProductionModeEnabled()) {
            applyUpdateRules(groupId, artifactId, data.getVersion(), artifactType,
                    TypedContent.create(effectiveContent, effectiveContentType), referencesAsDtos, hookPlan);
        }

        // Let write hooks inspect the content BEFORE the version is persisted, so a hook rejection
        // fails this write exactly like any other content validation failure.
        List<Runnable> afterPublish = isDraft ? List.of()
                : beforePublish(writeContext, TypedContent.create(effectiveContent, effectiveContentType));

        // Commit whatever a hook planned only now that rules and beforePublish have passed, and never
        // on a dry run.
        if (isNotDryRun(dryRun)) {
            hookPlan.commit();
        }

        EditableVersionMetaDataDto metaDataDto = EditableVersionMetaDataDto.builder()
                .description(data.getDescription()).name(data.getName())
                .labels(inlineFieldTagService.withInlineTags(artifactType, effectiveContent, data.getLabels()))
                .build();
        ContentWrapperDto contentDto = ContentWrapperDto.builder().contentType(effectiveContentType).content(effectiveContent)
                .references(referencesAsDtos).build();

        ArtifactVersionMetaDataDto vmd = storage.createArtifactVersion(
                new GroupId(groupId).getRawGroupIdWithNull(), artifactId, data.getVersion(), artifactType,
                contentDto, metaDataDto, data.getBranches(), isDraft, dryRun != null && dryRun, owner);

        if (isNotDryRun(dryRun)) {
            afterPublish.forEach(Runnable::run);
        }

        return V3ApiUtil.dtoToVersionMetaData(vmd);
    }

    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID, "1", MPK_ARTIFACT_ID})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public BranchMetaData createBranch(String groupId, String artifactId, CreateBranch data) {
        ParameterValidationUtils.requireParameter("body", data);
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter("branchId", data.getBranchId());

        GA ga = new GA(groupId, artifactId);
        BranchId bid = new BranchId(data.getBranchId());
        BranchMetaDataDto branchDto = storage.createBranch(ga, bid, data.getDescription(),
                data.getVersions());
        return V3ApiUtil.dtoToBranchMetaData(branchDto);
    }

    @Override
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Read)
    public BranchSearchResults listBranches(String groupId, String artifactId, BigInteger offset,
            BigInteger limit) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);

        if (offset == null) {
            offset = BigInteger.valueOf(0);
        }
        if (limit == null) {
            limit = BigInteger.valueOf(20);
        }

        BranchSearchResultsDto dto = storage.getBranches(new GA(groupId, artifactId), normalizeOffset(offset),
                normalizeLimitUnbounded(limit));
        return V3ApiUtil.dtoToSearchResults(dto);
    }

    @Override
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Read)
    public BranchMetaData getBranchMetaData(String groupId, String artifactId, String branchId) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);

        BranchMetaDataDto branch = storage.getBranchMetaData(new GA(groupId, artifactId),
                new BranchId(branchId));
        return V3ApiUtil.dtoToBranchMetaData(branch);
    }

    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID, "1", MPK_ARTIFACT_ID})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public void updateBranchMetaData(String groupId, String artifactId, String branchId,
            EditableBranchMetaData data) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter("branchId", branchId);

        EditableBranchMetaDataDto dto = EditableBranchMetaDataDto.builder().description(data.getDescription())
                .build();
        storage.updateBranchMetaData(new GA(groupId, artifactId), new BranchId(branchId), dto);
    }

    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID, "1", MPK_ARTIFACT_ID})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public void deleteBranch(String groupId, String artifactId, String branchId) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter("branchId", branchId);

        storage.deleteBranch(new GA(groupId, artifactId), new BranchId(branchId));
    }

    @Override
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Read)
    public VersionSearchResults listBranchVersions(String groupId, String artifactId, String branchId,
            BigInteger offset, BigInteger limit) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter("branchId", branchId);

        if (offset == null) {
            offset = BigInteger.valueOf(0);
        }
        if (limit == null) {
            limit = BigInteger.valueOf(20);
        }

        GA ga = new GA(groupId, artifactId);
        BranchId bid = new BranchId(branchId);

        // Throw 404 if the artifact or branch does not exist.
        storage.getBranchMetaData(ga, bid);

        VersionSearchResultsDto results = storage.getBranchVersions(ga, bid, normalizeOffset(offset),
                normalizeLimitUnbounded(limit));
        return searchResultPermissions.addTo(V3ApiUtil.dtoToSearchResults(results));
    }

    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID, "1", MPK_ARTIFACT_ID})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public void replaceBranchVersions(String groupId, String artifactId, String branchId,
            ReplaceBranchVersions data) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter("branchId", branchId);
        ParameterValidationUtils.requireParameter("versions", data.getVersions());

        GA ga = new GA(groupId, artifactId);
        BranchId bid = new BranchId(branchId);

        // Throw 404 if the artifact or branch does not exist.
        storage.getBranchMetaData(ga, bid);

        storage.replaceBranchVersions(ga, bid, data.getVersions().stream().map(VersionId::new).toList());
    }

    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID, "1", MPK_ARTIFACT_ID})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public void addVersionToBranch(String groupId, String artifactId, String branchId,
            AddVersionToBranch data) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter("branchId", branchId);

        GA ga = new GA(groupId, artifactId);
        BranchId bid = new BranchId(branchId);

        // Throw 404 if the artifact or branch does not exist.
        storage.getBranchMetaData(ga, bid);

        storage.appendVersionToBranch(ga, bid, new VersionId(data.getVersion()));
    }

    // ========== Not endpoints: ==========

    /**
     * Looks up the artifact type for the given artifact.
     *
     * @param groupId
     * @param artifactId
     */
    private String lookupArtifactType(String groupId, String artifactId) {
        return storage.getArtifactMetaData(new GroupId(groupId).getRawGroupIdWithNull(), artifactId)
                .getArtifactType();
    }

    private String getContentType(CreateArtifact data) {
        if (data.getFirstVersion() != null && data.getFirstVersion().getContent() != null) {
            return data.getFirstVersion().getContent().getContentType();
        }
        return null;
    }

    /**
     * Resolves the content from a {@link VersionContent}, decoding from base64 if the encoding
     * property is set to "base64".
     *
     * @param vc the version content
     * @return the resolved content string
     */
    private String resolveContent(VersionContent vc) {
        String content = vc.getContent();
        if (VersionContent.Encoding.base64.equals(vc.getEncoding())) {
            try {
                byte[] decoded = Base64.getDecoder().decode(content);
                content = new String(decoded, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                throw new BadRequestException("Invalid base64-encoded content");
            }
        }
        return content;
    }

    private ContentHandle getContent(CreateArtifact data) {
        if (data.getFirstVersion() != null && data.getFirstVersion().getContent() != null) {
            return ContentHandle.create(resolveContent(data.getFirstVersion().getContent()));
        }
        return null;
    }

    private List<ArtifactReference> getReferences(CreateArtifact data) {
        if (data.getFirstVersion() != null && data.getFirstVersion().getContent() != null) {
            return data.getFirstVersion().getContent().getReferences();
        }
        return null;
    }

    private CreateArtifactResponse handleIfExists(String groupId, String artifactId,
            IfArtifactExists ifExists, CreateVersion theVersion, boolean canonical, Boolean dryRun) {
        if (ifExists == null || theVersion == null) {
            ifExists = IfArtifactExists.FAIL;
        }

        switch (ifExists) {
            case CREATE_VERSION:
                UpdateContentPlan prepared = prepareUpdateContent(groupId, artifactId, theVersion);
                return updateArtifactInternal(groupId, artifactId, theVersion, prepared, dryRun);
            case FIND_OR_CREATE_VERSION:
                return handleIfExistsReturnOrUpdate(groupId, artifactId, theVersion, canonical, dryRun);
            default:
                throw new ArtifactAlreadyExistsException(groupId, artifactId);
        }
    }

    private CreateArtifactResponse handleIfExistsReturnOrUpdate(String groupId, String artifactId,
            CreateVersion theVersion, boolean canonical, Boolean dryRun) {
        // Match against the content as it would be stored: write hooks may rewrite it (e.g. embedded
        // schemas replaced by $refs), so the submitted content would never match an existing version.
        // Nothing a hook planned is committed here; if a match is found below, the plan is discarded
        // without ever running its commit.
        UpdateContentPlan prepared = prepareUpdateContent(groupId, artifactId, theVersion);
        try {
            // Find the version
            TypedContent content = TypedContent.create(prepared.content().getContent(), prepared.content().getContentType());
            ArtifactVersionMetaDataDto vmdDto = this.storage.getArtifactVersionMetaDataByContent(
                    new GroupId(groupId).getRawGroupIdWithNull(), artifactId, canonical, content,
                    prepared.content().getReferences());
            VersionMetaData vmd = V3ApiUtil.dtoToVersionMetaData(vmdDto);

            // Return the artifact metadata from the prepared plan
            ArtifactMetaData amd = V3ApiUtil.dtoToArtifactMetaData(prepared.artifactMetaData());

            return CreateArtifactResponse.builder().artifact(amd).version(vmd).build();
        } catch (ArtifactNotFoundException nfe) {
            // This is OK - we'll update the artifact if there is no matching content already there.
        }
        return updateArtifactInternal(groupId, artifactId, theVersion, prepared, dryRun);
    }

    /**
     * Runs the write hooks' content rewrite for a version added through createArtifact's ifExists
     * handling, the same way createArtifactVersion does.
     *
     * <p>
     * Hooks may plan to write to storage (e.g. registering extracted schemas), so this checks
     * artifact-level write access first, like {@link #updateArtifactInternal} does: createArtifact
     * itself only checks the group. Not private, so the authorization interceptor applies to this
     * self-invocation.
     * </p>
     *
     * @return the content, content type and references (submitted plus hook-added) to store, and the
     *         hook plan to commit (or discard) once the caller decides whether to write a new version
     */
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    protected UpdateContentPlan prepareUpdateContent(String groupId, String artifactId, CreateVersion theVersion) {
        ContentHandle content = ContentHandle.create(resolveContent(theVersion.getContent()));
        String contentType = theVersion.getContent().getContentType();
        // Transform the given references into dtos and set the contentId, this will also detect if any of the
        // passed references does not exist.
        List<ArtifactReferenceDto> references = toReferenceDtos(theVersion.getContent().getReferences());
        ArtifactMetaDataDto artifactMetaData = storage.getArtifactMetaData(
                new GroupId(groupId).getRawGroupIdWithNull(), artifactId);
        String artifactType = artifactMetaData.getArtifactType();
        VersionWriteContext writeContext = new VersionWriteContext(VersionWriteContext.Operation.CREATE_VERSION,
                storage, new GA(groupId, artifactId), artifactType, securityIdentity.getPrincipal().getName());
        HookPlan hookPlan = planContent(writeContext, content, contentType, references);
        if (hookPlan.content() != null) {
            content = hookPlan.content().getContent();
            contentType = hookPlan.content().getContentType();
            references.addAll(hookPlan.content().getReferences());
        }
        List<ArtifactReferenceDto> autoMatched = Boolean.TRUE.equals(theVersion.getAutoReferences())
                ? autoMatchReferences(groupId, artifactType, content, contentType, references)
                : List.of();
        references.addAll(autoMatched);
        ContentWrapperDto merged = ContentWrapperDto.builder().content(content).contentType(contentType)
                .references(references).build();
        return new UpdateContentPlan(merged, hookPlan, artifactMetaData);
    }

    /**
     * Content prepared for a version update.
     *
     * @param content          the content, content type and all references to store
     * @param hookPlan         the write hooks' plan for {@code content}; {@link HookPlan#commit()} must run before
     *                         persisting a version built from it, and never if {@code content} is discarded instead
     * @param artifactMetaData the existing artifact metadata snapshot loaded when preparing the content
     */
    private record UpdateContentPlan(ContentWrapperDto content, HookPlan hookPlan,
            ArtifactMetaDataDto artifactMetaData) {
    }

    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    protected CreateArtifactResponse updateArtifactInternal(String groupId, String artifactId,
            CreateVersion theVersion, UpdateContentPlan prepared, Boolean dryRun) {
        String version = theVersion.getVersion();
        String name = theVersion.getName();
        String description = theVersion.getDescription();
        List<String> branches = theVersion.getBranches();
        Map<String, String> labels = theVersion.getLabels();
        String contentType = prepared.content().getContentType();
        ContentHandle content = prepared.content().getContent();
        boolean isDraftVersion = theVersion.getIsDraft() != null && theVersion.getIsDraft();

        String artifactType = prepared.artifactMetaData().getArtifactType();

        final String owner = securityIdentity.getPrincipal().getName();

        final List<ArtifactReferenceDto> referencesAsDtos = prepared.content().getReferences();

        // Apply rules only if not a draft version (unless draft production mode is enabled)
        if (!isDraftVersion || restConfig.isDraftProductionModeEnabled()) {
            applyUpdateRules(groupId, artifactId, version, artifactType, TypedContent.create(content, contentType),
                    referencesAsDtos, prepared.hookPlan());
        }

        // Let write hooks inspect the content BEFORE the version is persisted, so a hook rejection
        // fails this write exactly like any other content validation failure.
        List<Runnable> afterPublish = isDraftVersion ? List.of()
                : beforePublish(new VersionWriteContext(VersionWriteContext.Operation.CREATE_VERSION, storage,
                        new GA(groupId, artifactId), artifactType, owner), TypedContent.create(content, contentType));

        // Commit whatever a hook planned only now that rules and beforePublish have passed, and never
        // on a dry run.
        if (isNotDryRun(dryRun)) {
            prepared.hookPlan().commit();
        }

        EditableVersionMetaDataDto metaData = EditableVersionMetaDataDto.builder().name(name)
                .description(description)
                .labels(inlineFieldTagService.withInlineTags(artifactType, content, labels)).build();
        ContentWrapperDto contentDto = ContentWrapperDto.builder().contentType(contentType).content(content)
                .references(referencesAsDtos).build();
        ArtifactVersionMetaDataDto vmdDto = storage.createArtifactVersion(groupId, artifactId, version,
                artifactType, contentDto, metaData, branches, isDraftVersion, dryRun != null && dryRun, owner);

        if (isNotDryRun(dryRun)) {
            afterPublish.forEach(Runnable::run);
        }

        VersionMetaData vmd = V3ApiUtil.dtoToVersionMetaData(vmdDto);

        // Reuse the artifact metadata snapshot loaded in prepareUpdateContent; creating a version
        // without artifact metadata does not modify artifact-level fields (name, labels, modifiedOn),
        // though concurrent edits or write hooks updating the artifact in between will not be reflected.
        ArtifactMetaData amd = V3ApiUtil.dtoToArtifactMetaData(prepared.artifactMetaData());

        return CreateArtifactResponse.builder().artifact(amd).version(vmd).build();
    }

    /** Fills in the content of a version whose artifact type has no content (requires no body field). */
    private static void defaultToEmptyContent(CreateVersion data) {
        if (data.getContent() == null) {
            data.setContent(new VersionContent());
        }
        data.getContent().setContent("");
        data.getContent().setContentType(ContentTypes.APPLICATION_EMPTY);
    }

    /** @return true unless {@code dryRun} is explicitly set */
    private static boolean isNotDryRun(Boolean dryRun) {
        return dryRun == null || !dryRun;
    }

    /**
     * Resolves references (seeing a hook's planned, not-yet-persisted content through {@code hookPlan})
     * and applies the configured rules for a version update.
     */
    private void applyUpdateRules(String groupId, String artifactId, String version, String artifactType,
            TypedContent typedContent, List<ArtifactReferenceDto> referencesAsDtos, HookPlan hookPlan) {
        final Map<String, TypedContent> resolvedReferences = ReferenceResolution.recursivelyResolveReferences(
                referencesAsDtos, hookPlan.loader(accessGuard.referenceLoader()));
        rulesService.applyRulesForNewVersion(new GroupId(groupId).getRawGroupIdWithNull(), artifactId, version,
                artifactType, typedContent, RuleApplicationType.UPDATE,
                V3ApiUtil.referenceDtosToReferences(referencesAsDtos), resolvedReferences);
    }

    /**
     * Detects the references in {@code content} and matches them to existing artifacts in {@code groupId}.
     * References already in {@code existing} are left alone; detected references to a resource that an existing
     * reference covers are mapped to that reference's target (see {@link ReferenceMatcher#match}).
     *
     * @param groupId the group of the artifact being written, as received by the REST method
     * @param artifactType the (resolved) type of the artifact being written
     * @param content the content to scan for references
     * @param contentType the content type of {@code content}
     * @param existing the references already supplied (explicitly or by write hooks)
     * @return the matched references, to be added to {@code existing}
     * @throws ReferenceAutoMatchException if any reference cannot be matched or is ambiguous
     * @throws InvalidContentException if the content cannot be parsed to detect its references
     */
    private List<ArtifactReferenceDto> autoMatchReferences(String groupId, String artifactType,
            ContentHandle content, String contentType, List<ArtifactReferenceDto> existing) {
        ReferenceFinder finder = factory.getArtifactTypeProvider(artifactType).getReferenceFinder();
        Set<ExternalReference> found;
        try {
            found = finder.findExternalReferences(TypedContent.create(content, contentType));
        } catch (ReferenceFinderException e) {
            // Malformed content is a client error. Keep the parser's message out of the response.
            log.debug("Unable to detect references for auto-matching", e);
            throw new InvalidContentException("Unable to detect references: the content could not be parsed as "
                    + artifactType + ".");
        }
        ReferenceMatch match = referenceMatcher.match(groupId, artifactType, found, existing);
        if (match.hasProblems()) {
            throw new ReferenceAutoMatchException(match.problems());
        }
        // Store the raw group ID, exactly as explicit references are stored (see toReferenceDtos)
        match.matched().forEach(ref -> ref.setGroupId(new GroupId(ref.getGroupId()).getRawGroupIdWithNull()));
        return match.matched();
    }

    private List<ArtifactReferenceDto> toReferenceDtos(List<ArtifactReference> references) {
        if (references == null) {
            references = Collections.emptyList();
        }
        return references.stream()
                .peek(r -> r.setGroupId(new GroupId(r.getGroupId()).getRawGroupIdWithNull()))
                .map(V3ApiUtil::referenceToDto).collect(toList());
    }

    /**
     * @see io.apicurio.registry.rest.v3.GroupsResource#importMcpTools(java.lang.String, java.lang.String,
     *      io.apicurio.registry.rest.v3.beans.McpToolImportRequest)
     */
    @Override
    // The request body is not extracted: its headers may carry credentials for the MCP server.
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID, "1", MPK_ARTIFACT_ID})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public Response importMcpTools(String groupId, String artifactId, McpToolImportRequest data) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        if (!mcpToolImportHandler.isResolvable()) {
            throw new ConflictException("Importing tools from MCP servers is not available.");
        }
        if (data != null && Boolean.TRUE.equals(data.getAsync())) {
            McpToolImportJobStatus status = mcpToolImportHandler.get().startImport(groupId, artifactId, data);
            return Response.accepted(status)
                    .location(UriBuilder.fromPath("/apis/registry/v3/groups/{groupId}/artifacts/{artifactId}"
                            + "/mcp-import/status").build(groupId, artifactId))
                    .build();
        }
        return Response.ok(mcpToolImportHandler.get().importTools(groupId, artifactId, data)).build();
    }

    /**
     * @see io.apicurio.registry.rest.v3.GroupsResource#getMcpToolImportStatus(java.lang.String, java.lang.String)
     */
    @Override
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID, "1", MPK_ARTIFACT_ID})
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Read)
    public McpToolImportJobStatus getMcpToolImportStatus(String groupId, String artifactId) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        if (!mcpToolImportHandler.isResolvable()) {
            throw new ConflictException("Importing tools from MCP servers is not available.");
        }
        return mcpToolImportHandler.get().getImportStatus(groupId, artifactId);
    }

    /**
     * @see io.apicurio.registry.rest.v3.GroupsResource#syncAgentInventory(java.lang.String,
     *      io.apicurio.registry.rest.v3.beans.AgentInventorySyncRequest)
     */
    @Override
    // The request body is not extracted: its headers may carry credentials for the inventory source.
    @MethodMetadata(extractParameters = {"0", MPK_GROUP_ID})
    @Audited
    @Authorized(style = AuthorizedStyle.GroupOnly, level = AuthorizedLevel.Write)
    public AgentInventorySyncResult syncAgentInventory(String groupId, AgentInventorySyncRequest data) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        if (!agentInventorySyncHandler.isResolvable()) {
            throw new ConflictException("Syncing agent inventories is not available.");
        }
        return agentInventorySyncHandler.get().sync(groupId, data);
    }

    /**
     * @see io.apicurio.registry.rest.v3.GroupsResource#renderPromptTemplate(java.lang.String,
     *      java.lang.String, java.lang.String, io.apicurio.registry.rest.v3.beans.RenderPromptRequest)
     */
    @Override
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Read)
    public RenderPromptResponse renderPromptTemplate(String groupId, String artifactId,
            String versionExpression, RenderPromptRequest data) {

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter("versionExpression", versionExpression);
        ParameterValidationUtils.requireParameter("data", data);
        ParameterValidationUtils.requireParameter("variables", data.getVariables());

        if (!promptRenderHandler.isResolvable()) {
            throw new NotFoundException("Prompt rendering is not available");
        }
        return promptRenderHandler.get().render(groupId, artifactId, versionExpression, data);
    }

    /**
     * Requires read access to every submitted reference, transitively, as registering content that
     * references an artifact does; the content is loaded only to follow nested references.
     */
    private void authorizeReferences(List<ArtifactReferenceDto> references) {
        if (references != null && !references.isEmpty() && accessGuard.isEnforced(AuthorizedLevel.Read)) {
            ReferenceResolution.recursivelyResolveReferences(references, accessGuard.referenceLoader());
        }
    }

    /**
     * Runs the {@link ArtifactVersionWriteHook#planContent} stage of every write hook, feeding each
     * hook the output of the previous one.
     *
     * <p>Hooks may plan to write other artifacts (e.g. extracted schemas), so the submitted references
     * are authorized first: a request that will be rejected for referencing an unreadable artifact must
     * not leave hook writes behind. This applies to drafts too, although they skip the rules.</p>
     *
     * <p>Nothing a hook plans is written here: {@link HookPlan#commits()} must be run by the caller
     * after rules and every hook's {@code beforePublish} have passed, and only outside a dry run. Until
     * then, {@link HookPlan#plannedReferencedContent()} lets reference resolution and rules see content
     * that is planned but not yet persisted.</p>
     *
     * @return the combined plan; {@link HookPlan#content()} is {@code null} if no hook changed the content
     */
    private HookPlan planContent(VersionWriteContext context, ContentHandle content, String contentType,
            List<ArtifactReferenceDto> submittedReferences) {
        authorizeReferences(submittedReferences);
        ContentWrapperDto result = null;
        Map<ArtifactReferenceDto, ContentWrapperDto> plannedReferencedContent = new HashMap<>();
        List<Runnable> commits = new ArrayList<>();
        for (ArtifactVersionWriteHook hook : writeHooks) {
            ContentHandle currentContent = result != null ? result.getContent() : content;
            String currentContentType = result != null ? result.getContentType() : contentType;
            ContentPlan plan = hook.planContent(context, TypedContent.create(currentContent, currentContentType));
            if (plan != null) {
                ContentWrapperDto prepared = plan.content();
                List<ArtifactReferenceDto> references = new ArrayList<>();
                if (result != null) {
                    references.addAll(result.getReferences());
                }
                if (prepared.getReferences() != null) {
                    references.addAll(prepared.getReferences());
                }
                result = ContentWrapperDto.builder().content(prepared.getContent())
                        .contentType(prepared.getContentType()).references(references).build();
                plannedReferencedContent.putAll(plan.plannedReferencedContent());
                commits.add(plan.commit());
            }
        }
        return new HookPlan(result, plannedReferencedContent, commits);
    }

    /**
     * The result of running every write hook's {@link ArtifactVersionWriteHook#planContent}.
     *
     * @param content the combined rewrite, or {@code null} if no hook changed the content
     * @param plannedReferencedContent content planned, but not yet persisted, for references the rewrite
     *            introduced; merge into a reference loader before resolving references or applying rules
     * @param commits writes whatever the plan depends on; run once, after rules and every hook's
     *            {@code beforePublish} have passed, and only outside a dry run
     */
    private record HookPlan(ContentWrapperDto content, Map<ArtifactReferenceDto, ContentWrapperDto> plannedReferencedContent,
            List<Runnable> commits) {

        /** @return a reference loader that prefers planned content over loading it with {@code fallback} */
        Function<ArtifactReferenceDto, ContentWrapperDto> loader(Function<ArtifactReferenceDto, ContentWrapperDto> fallback) {
            return AuthorizingReferenceLoader.preferring(plannedReferencedContent, fallback);
        }

        void commit() {
            commits.forEach(Runnable::run);
        }
    }

    /**
     * Runs the {@link ArtifactVersionWriteHook#beforePublish} stage of every write hook. Any hook may
     * throw to reject the write.
     *
     * @return the actions to run once the version has been persisted (outside of a dry run)
     */
    private List<Runnable> beforePublish(VersionWriteContext context, TypedContent content) {
        List<Runnable> actions = new ArrayList<>();
        for (ArtifactVersionWriteHook hook : writeHooks) {
            Runnable action = hook.beforePublish(context, content);
            if (action != null) {
                actions.add(action);
            }
        }
        return actions;
    }

    /**
     * @see io.apicurio.registry.rest.v3.GroupsResource#exportArtifactVersion(java.lang.String,
     *      java.lang.String, java.lang.String)
     */
    @Override
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Read)
    public Response exportArtifactVersion(String groupId, String artifactId, String versionExpression) {
        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter("versionExpression", versionExpression);

        var gav = VersionExpressionParser.parse(new GA(groupId, artifactId), versionExpression,
                (ga, branchId) -> storage.getBranchTip(ga, branchId, RetrievalBehavior.SKIP_DISABLED_LATEST));

        // Verify the artifact exists and is of type PROTOBUF
        ArtifactVersionMetaDataDto versionMetaData = storage.getArtifactVersionMetaData(
                gav.getRawGroupIdWithNull(), gav.getRawArtifactId(), gav.getRawVersionId());

        if (versionMetaData.getState() == VersionState.DISABLED) {
            throw new VersionNotFoundException(groupId, artifactId, versionExpression);
        }

        String artifactType = versionMetaData.getArtifactType();
        if (!"PROTOBUF".equals(artifactType)) {
            throw new BadRequestException(
                    "Export as ZIP is only supported for PROTOBUF artifacts, but artifact type was: " + artifactType);
        }

        return protobufExporter.exportVersionAsZip(
                gav.getRawGroupIdWithNull(), gav.getRawArtifactId(), gav.getRawVersionId());
    }



    @Override
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Read)
    public ContractMetadata getContractMetadata(String groupId, String artifactId) {

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);

        ArtifactMetaDataDto dto = storage.getArtifactMetaData(
                new GroupId(groupId).getRawGroupIdWithNull(), artifactId);
        ContractMetadataDto contractDto = contractMetadataMapper.fromLabels(dto.getLabels());
        return toContractMetadataBean(contractDto);
    }

    @Override
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public ContractMetadata updateContractMetadata(String groupId, String artifactId,
            EditableContractMetadata data) {

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter("data", data);

        String rawGroupId = new GroupId(groupId).getRawGroupIdWithNull();

        // Build the editable DTO from the REST bean
        EditableContractMetadataDto editableDto = EditableContractMetadataDto.builder()
                .status(data.getStatus() != null
                        ? ContractStatus.valueOf(data.getStatus().value()) : null)
                .ownerTeam(data.getOwnerTeam())
                .ownerDomain(data.getOwnerDomain())
                .supportContact(data.getSupportContact())
                .classification(data.getClassification() != null
                        ? DataClassification.valueOf(data.getClassification().value()) : null)
                .stage(data.getStage() != null
                        ? PromotionStage.valueOf(data.getStage().value()) : null)
                .compatibilityGroup(data.getCompatibilityGroup())
                .build();

        contractMetadataValidator.validate(editableDto);

        // Resolve the contract id and the labels to store before handing them to storage, so that a
        // KafkaSQL journal message carries the resolved values.
        ArtifactMetaDataDto existing = storage.getArtifactMetaData(rawGroupId, artifactId);
        Map<String, String> existingLabels = existing.getLabels() != null ? existing.getLabels() : Map.of();
        String contractId = ContractLabels.findContractId(existingLabels);
        String prefix = ContractLabels.prefixFor(contractId);
        ContractMetadataDto current = contractMetadataMapper.fromLabels(existingLabels, contractId);

        // The metadata endpoint follows the same lifecycle rules as the status and promote endpoints
        if (editableDto.getStatus() != null) {
            contractMetadataValidator.validateStatusTransition(current.getStatus(), editableDto.getStatus());
        }
        ContractStatus resultingStatus = editableDto.getStatus() != null ? editableDto.getStatus()
                : current.getStatus();
        if (editableDto.getStage() != null && editableDto.getStage() != current.getStage()) {
            promotionService.validateTransition(current.getStage(), editableDto.getStage(), resultingStatus);
        }

        // Replace only the editable fields: the contract id, version, SLA, quality and lifecycle
        // labels stay, so the artifact keeps its link to its ODCS contract. An omitted status or
        // stage is kept too, so the lifecycle cannot be reset by leaving it out.
        Map<String, String> contractLabels = new HashMap<>();
        existingLabels.forEach((key, value) -> {
            if (key.startsWith(prefix) && !ContractLabels.isEditableMetadataKey(prefix, key)) {
                contractLabels.put(key, value);
            }
        });
        contractLabels.putAll(contractMetadataMapper.toLabels(editableDto, prefix));
        if (editableDto.getStatus() != null && editableDto.getStatus() != current.getStatus()) {
            String today = LocalDate.now(ZoneId.systemDefault()).toString();
            if (editableDto.getStatus() == ContractStatus.STABLE) {
                contractLabels.putIfAbsent(prefix + ContractLabels.SUFFIX_STABLE_DATE, today);
            } else if (editableDto.getStatus() == ContractStatus.DEPRECATED) {
                contractLabels.putIfAbsent(prefix + ContractLabels.SUFFIX_DEPRECATED_DATE, today);
            }
        }

        // Persist the metadata and fire the metadata updated event. The status and stage changes were
        // validated against their current values, so they only apply if neither changed since.
        Map<String, String> expected = new HashMap<>();
        expected.put(prefix + ContractLabels.SUFFIX_STATUS, existingLabels.get(prefix + ContractLabels.SUFFIX_STATUS));
        expected.put(prefix + ContractLabels.SUFFIX_STAGE, existingLabels.get(prefix + ContractLabels.SUFFIX_STAGE));
        storage.updateContractMetadata(rawGroupId, artifactId, prefix, contractLabels, expected);

        // Audit log
        contractAuditService.recordAction(rawGroupId, artifactId, null,
                "METADATA_UPDATED", securityIdentity.getPrincipal().getName(), null);

        // Return the updated contract metadata
        ArtifactMetaDataDto updated = storage.getArtifactMetaData(rawGroupId, artifactId);
        ContractMetadataDto result = contractMetadataMapper.fromLabels(
                updated.getLabels(), contractId);
        return toContractMetadataBean(result);
    }

    @Override
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Read)
    public ContractRuleSet getArtifactContractRuleset(String groupId, String artifactId) {

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);

        ContractRuleSetDto dto = storage.getArtifactContractRuleset(
                new GroupId(groupId).getRawGroupIdWithNull(), artifactId);
        return toContractRuleSetBean(dto);
    }

    @Override
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public ContractRuleSet setArtifactContractRuleset(String groupId, String artifactId,
            ContractRuleSet data) {

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);

        ContractRuleSetDto dto = toContractRuleSetDto(data);
        String rawGroupId = new GroupId(groupId).getRawGroupIdWithNull();
        storage.setArtifactContractRuleset(rawGroupId, artifactId, dto);
        contractAuditService.recordAction(rawGroupId, artifactId, null, "RULESET_CONFIGURED",
                securityIdentity.getPrincipal().getName(), describeRuleset(dto));
        return data;
    }

    @Override
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public void deleteArtifactContractRuleset(String groupId, String artifactId) {

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);

        String rawGroupId = new GroupId(groupId).getRawGroupIdWithNull();
        storage.deleteArtifactContractRuleset(rawGroupId, artifactId);
        contractAuditService.recordAction(rawGroupId, artifactId, null, "RULESET_DELETED",
                securityIdentity.getPrincipal().getName(), null);
    }

    @Override
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Read)
    public ContractRuleSet getVersionContractRuleset(String groupId, String artifactId,
            String versionExpression) {

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter("versionExpression", versionExpression);

        var gav = VersionExpressionParser.parse(new GA(groupId, artifactId), versionExpression,
                (ga, branchId) -> storage.getBranchTip(ga, branchId, RetrievalBehavior.SKIP_DISABLED_LATEST));

        ContractRuleSetDto dto = storage.getVersionContractRuleset(
                gav.getRawGroupIdWithNull(), gav.getRawArtifactId(), gav.getRawVersionId());
        return toContractRuleSetBean(dto);
    }

    @Override
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public ContractRuleSet setVersionContractRuleset(String groupId, String artifactId,
            String versionExpression, ContractRuleSet data) {

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter("versionExpression", versionExpression);

        var gav = VersionExpressionParser.parse(new GA(groupId, artifactId), versionExpression,
                (ga, branchId) -> storage.getBranchTip(ga, branchId, RetrievalBehavior.SKIP_DISABLED_LATEST));

        ContractRuleSetDto dto = toContractRuleSetDto(data);
        storage.setVersionContractRuleset(
                gav.getRawGroupIdWithNull(), gav.getRawArtifactId(), gav.getRawVersionId(), dto);
        contractAuditService.recordAction(gav.getRawGroupIdWithNull(), gav.getRawArtifactId(),
                gav.getRawVersionId(), "RULESET_CONFIGURED", securityIdentity.getPrincipal().getName(),
                describeRuleset(dto));
        return data;
    }

    @Override
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public void deleteVersionContractRuleset(String groupId, String artifactId,
            String versionExpression) {

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter("versionExpression", versionExpression);

        var gav = VersionExpressionParser.parse(new GA(groupId, artifactId), versionExpression,
                (ga, branchId) -> storage.getBranchTip(ga, branchId, RetrievalBehavior.SKIP_DISABLED_LATEST));

        storage.deleteVersionContractRuleset(
                gav.getRawGroupIdWithNull(), gav.getRawArtifactId(), gav.getRawVersionId());
        contractAuditService.recordAction(gav.getRawGroupIdWithNull(), gav.getRawArtifactId(),
                gav.getRawVersionId(), "RULESET_DELETED", securityIdentity.getPrincipal().getName(), null);
    }

    private static String describeRuleset(ContractRuleSetDto dto) {
        int domain = dto.getDomainRules() != null ? dto.getDomainRules().size() : 0;
        int migration = dto.getMigrationRules() != null ? dto.getMigrationRules().size() : 0;
        return domain + " domain rule(s), " + migration + " migration rule(s)";
    }

    @Override
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public ContractMetadata transitionContractStatus(String groupId, String artifactId,
            ContractStatusTransition data) {

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter("data", data);
        ParameterValidationUtils.requireParameter("status", data.getStatus());

        String rawGroupId = new GroupId(groupId).getRawGroupIdWithNull();
        ContractStatus targetStatus = ContractStatus.valueOf(data.getStatus().value());

        // Get current metadata to check current status
        ArtifactMetaDataDto existing = storage.getArtifactMetaData(rawGroupId, artifactId);
        String contractId = ContractLabels.findContractId(existing.getLabels());
        ContractMetadataDto currentMetadata = contractMetadataMapper.fromLabels(
                existing.getLabels(), contractId);

        // Validate transition
        contractMetadataValidator.validateStatusTransition(currentMetadata.getStatus(), targetStatus);

        // Apply the transition and fire the status changed event. The prefix and the lifecycle
        // date are resolved here so that every KafkaSQL replica applies the same values on
        // replay rather than recomputing them.
        String prefix = ContractLabels.prefixFor(contractId);
        storage.transitionContractStatus(rawGroupId, artifactId,
                currentMetadata.getStatus() != null ? currentMetadata.getStatus().name() : null,
                targetStatus.name(), prefix, LocalDate.now(ZoneId.systemDefault()).toString());

        // Audit log
        contractAuditService.recordAction(rawGroupId, artifactId, null,
                "STATUS_CHANGED", securityIdentity.getPrincipal().getName(),
                (currentMetadata.getStatus() != null ? currentMetadata.getStatus().name() : "null")
                        + " -> " + targetStatus.name());

        ArtifactMetaDataDto updated = storage.getArtifactMetaData(rawGroupId, artifactId);
        ContractMetadataDto result = contractMetadataMapper.fromLabels(
                updated.getLabels(), contractId);
        return toContractMetadataBean(result);
    }

    // -- Contract mapping helpers --

    private ContractMetadata toContractMetadataBean(ContractMetadataDto dto) {
        ContractMetadata bean = new ContractMetadata();
        if (dto.getStatus() != null) {
            bean.setStatus(ContractMetadata.Status.fromValue(dto.getStatus().name()));
        }
        bean.setOwnerTeam(dto.getOwnerTeam());
        bean.setOwnerDomain(dto.getOwnerDomain());
        bean.setSupportContact(dto.getSupportContact());
        if (dto.getClassification() != null) {
            bean.setClassification(
                    ContractMetadata.Classification.fromValue(dto.getClassification().name()));
        }
        if (dto.getStage() != null) {
            bean.setStage(ContractMetadata.Stage.fromValue(dto.getStage().name()));
        }
        bean.setStableDate(dto.getStableDate());
        bean.setDeprecatedDate(dto.getDeprecatedDate());
        bean.setDeprecationReason(dto.getDeprecationReason());
        bean.setCompatibilityGroup(dto.getCompatibilityGroup());
        return bean;
    }

    private ContractRuleSet toContractRuleSetBean(ContractRuleSetDto dto) {
        ContractRuleSet bean = new ContractRuleSet();
        bean.setDomainRules(dto.getDomainRules() != null
                ? dto.getDomainRules().stream().map(this::toContractRuleBean).collect(toList())
                : Collections.emptyList());
        bean.setMigrationRules(dto.getMigrationRules() != null
                ? dto.getMigrationRules().stream().map(this::toContractRuleBean).collect(toList())
                : Collections.emptyList());
        return bean;
    }

    private ContractRule toContractRuleBean(ContractRuleDto dto) {
        ContractRule bean = new ContractRule();
        bean.setName(dto.getName());
        if (dto.getKind() != null) {
            bean.setKind(ContractRule.Kind.fromValue(dto.getKind().name()));
        }
        bean.setType(dto.getType());
        if (dto.getMode() != null) {
            bean.setMode(ContractRule.Mode.fromValue(dto.getMode().name()));
        }
        bean.setExpr(dto.getExpr());
        if (dto.getParams() != null) {
            Params params = new Params();
            dto.getParams().forEach((k, v) -> params.setAdditionalProperty(k, v));
            bean.setParams(params);
        }
        if (dto.getTags() != null) {
            bean.setTags(new ArrayList<>(dto.getTags()));
        }
        if (dto.getOnSuccess() != null) {
            bean.setOnSuccess(ContractRule.OnSuccess.fromValue(dto.getOnSuccess().name()));
        }
        if (dto.getOnFailure() != null) {
            bean.setOnFailure(ContractRule.OnFailure.fromValue(dto.getOnFailure().name()));
        }
        bean.setDisabled(dto.isDisabled());
        return bean;
    }

    private ContractRuleSetDto toContractRuleSetDto(ContractRuleSet bean) {
        return ContractRuleSetDto.builder()
                .domainRules(bean.getDomainRules() != null
                        ? bean.getDomainRules().stream().map(this::toContractRuleDto).collect(toList())
                        : Collections.emptyList())
                .migrationRules(bean.getMigrationRules() != null
                        ? bean.getMigrationRules().stream().map(this::toContractRuleDto).collect(toList())
                        : Collections.emptyList())
                .build();
    }

    private Map<String, String> toStringMap(Map<String, Object> objectMap) {
        Map<String, String> result = new java.util.HashMap<>();
        objectMap.forEach((k, v) -> result.put(k, v != null ? v.toString() : null));
        return result;
    }

    private ContractRuleDto toContractRuleDto(ContractRule bean) {
        return ContractRuleDto.builder()
                .name(bean.getName())
                .kind(bean.getKind() != null ? RuleKind.valueOf(bean.getKind().value()) : null)
                .type(bean.getType())
                .mode(bean.getMode() != null ? RuleMode.valueOf(bean.getMode().value()) : null)
                .expr(bean.getExpr())
                .params(bean.getParams() != null ? toStringMap(bean.getParams().getAdditionalProperties()) : null)
                .tags(bean.getTags() != null ? new HashSet<>(bean.getTags()) : null)
                .onSuccess(bean.getOnSuccess() != null
                        ? RuleAction.valueOf(bean.getOnSuccess().value()) : null)
                .onFailure(bean.getOnFailure() != null
                        ? RuleAction.valueOf(bean.getOnFailure().value()) : null)
                .disabled(bean.getDisabled() != null && bean.getDisabled())
                .build();
    }

    // ========== ODCS Contract Endpoints ==========

    @Override
    @Audited
    @Authorized(style = AuthorizedStyle.GroupOnly, level = AuthorizedLevel.Write)
    public OdcsContractResult submitContract(String groupId, String data) {

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter("data", data);

        OdcsContract contract;
        try {
            contract = odcsParser.parse(data);
        } catch (OdcsParseException e) {
            throw new BadRequestException("Invalid ODCS contract: " + e.getMessage());
        }

        String contractId = contract.getId() != null ? contract.getId()
                : contract.getInfo() != null && contract.getInfo().getTitle() != null
                        ? contract.getInfo().getTitle().replaceAll("[^a-zA-Z0-9._\\-+]", "-")
                        : "odcs-contract-" + UUID.randomUUID();

        // The interceptor checked the group; grants must also allow writing this contract artifact
        accessGuard.requireGrantsAccess(AuthorizedLevel.Write, AuthorizedResource.artifact(groupId, contractId));

        String rawGroupId = new GroupId(groupId).getRawGroupIdWithNull();
        String version = contract.getInfo() != null ? contract.getInfo().getVersion() : null;
        ProjectionPlan plan = planProjection(contract, latestStoredContract(rawGroupId, contractId),
                contractId, rawGroupId);
        List<ArtifactReferenceDto> references = contractReferences(contract, rawGroupId);

        boolean createdArtifact = false;
        String createdVersion;
        try {
            createdVersion = storage.createArtifact(rawGroupId, contractId, ArtifactType.ODCS_CONTRACT,
                    EditableArtifactMetaDataDto.builder()
                            .name(contract.getInfo() != null ? contract.getInfo().getTitle() : contractId)
                            .description(
                                    contract.getInfo() != null ? contract.getInfo().getDescription() : null)
                            .build(),
                    version,
                    contractContent(data, references),
                    EditableVersionMetaDataDto.builder().build(),
                    List.of(), false, false, null).getRight().getVersion();
            createdArtifact = true;
        } catch (ArtifactAlreadyExistsException e) {
            createdVersion = createContractVersion(rawGroupId, contractId, version, data, references);
        }

        OdcsProjectionResult projection = applyContract(contract, plan, contractId, rawGroupId,
                createdArtifact, createdVersion);
        return toOdcsContractResult(contractId, contract, projection);
    }

    @Override
    @Authorized(style = AuthorizedStyle.GroupOnly, level = AuthorizedLevel.Read)
    public List<OdcsContractSummary> listContracts(String groupId, Integer limit,
            Integer offset) {

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);

        int effectiveLimit = 20;
        if (limit != null) {
            effectiveLimit = limit < 0 ? 1 : Math.min(limit, 500);
        }
        int effectiveOffset = offset != null ? Math.max(0, offset) : 0;

        String rawGroupId = new GroupId(groupId).getRawGroupIdWithNull();
        Set<SearchFilter> filters = Set.of(
                SearchFilter.ofGroupId(rawGroupId),
                SearchFilter.ofArtifactType(ArtifactType.ODCS_CONTRACT));

        ArtifactSearchResultsDto results = searchAuthorizer.searchArtifacts(filters,
                OrderBy.createdOn, OrderDirection.desc, effectiveOffset,
                effectiveLimit, false);

        return results.getArtifacts().stream()
                .map(meta -> {
                    OdcsContractSummary s = new OdcsContractSummary();
                    s.setContractId(meta.getArtifactId());
                    s.setName(meta.getName() != null ? meta.getName() : meta.getArtifactId());
                    return s;
                })
                .toList();
    }

    @Override
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Read)
    public String getContract(String groupId, String contractId) {

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(CONTRACT_ID_PARAM, contractId);

        String rawGroupId = new GroupId(groupId).getRawGroupIdWithNull();
        var gav = VersionExpressionParser.parse(new GA(rawGroupId, contractId), "branch=latest",
                (ga, branchId) -> storage.getBranchTip(ga, branchId, RetrievalBehavior.SKIP_DISABLED_LATEST));
        var content = storage.getArtifactVersionContent(
                gav.getRawGroupIdWithNull(), gav.getRawArtifactId(), gav.getRawVersionId());
        return content.getContent().content();
    }

    @Override
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public OdcsContractResult updateContract(String groupId, String contractId, String data) {

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(CONTRACT_ID_PARAM, contractId);
        ParameterValidationUtils.requireParameter("data", data);

        OdcsContract contract;
        try {
            contract = odcsParser.parse(data);
        } catch (OdcsParseException e) {
            throw new BadRequestException("Invalid ODCS contract: " + e.getMessage());
        }
        String rawGroupId = new GroupId(groupId).getRawGroupIdWithNull();

        String version = contract.getInfo() != null ? contract.getInfo().getVersion() : null;
        ProjectionPlan plan = planProjection(contract, latestStoredContract(rawGroupId, contractId),
                contractId, rawGroupId);
        String createdVersion = createContractVersion(rawGroupId, contractId, version, data,
                contractReferences(contract, rawGroupId));

        OdcsProjectionResult projection = applyContract(contract, plan, contractId, rawGroupId,
                false, createdVersion);
        return toOdcsContractResult(contractId, contract, projection);
    }

    @Override
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public void deleteContract(String groupId, String contractId) {

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(CONTRACT_ID_PARAM, contractId);

        String rawGroupId = new GroupId(groupId).getRawGroupIdWithNull();
        // Remove the projection first, from every schema any version of the contract targeted:
        // if that fails, the contract still exists and the delete can be retried.
        Set<GA> targets = new LinkedHashSet<>();
        for (String version : storage.getArtifactVersions(rawGroupId, contractId, Set.of())) {
            OdcsContract stored = storedContract(rawGroupId, contractId, version);
            if (stored != null) {
                targets.addAll(projectionTargets(stored, rawGroupId));
            }
        }
        removeProjection(contractId, targets);
        storage.deleteArtifact(rawGroupId, contractId);
    }

    /**
     * What applying a new contract version will touch, worked out before anything is stored: the
     * schema artifacts it targets, those the previous version targeted and it does not, and a
     * snapshot of the contract's current projection on all of them, to restore if projection fails.
     */
    private record ProjectionPlan(Set<GA> targets, Set<GA> dropped,
            List<OdcsProjectionEngine.Snapshot> snapshots) {
    }

    private ProjectionPlan planProjection(OdcsContract contract, OdcsContract previous, String contractId,
            String rawGroupId) {
        Set<GA> targets = projectionTargets(contract, rawGroupId);
        Set<GA> dropped = previous != null ? projectionTargets(previous, rawGroupId) : new LinkedHashSet<>();
        dropped.removeAll(targets);
        List<OdcsProjectionEngine.Snapshot> snapshots = new ArrayList<>();
        for (GA target : union(targets, dropped)) {
            if (artifactExists(target)) {
                snapshots.add(odcsProjectionEngine.snapshot(contractId, target.getRawGroupIdWithNull(),
                        target.getRawArtifactId()));
            }
        }
        return new ProjectionPlan(targets, dropped, snapshots);
    }

    private static Set<GA> union(Set<GA> first, Set<GA> second) {
        Set<GA> all = new LinkedHashSet<>(first);
        all.addAll(second);
        return all;
    }

    /**
     * Projects a newly stored contract version, then removes the projection from the schemas the
     * previous version targeted and this one does not. If anything fails, the new version (or the
     * new contract artifact) is deleted and every affected schema is put back exactly as it was.
     */
    private OdcsProjectionResult applyContract(OdcsContract contract, ProjectionPlan plan,
            String contractId, String rawGroupId, boolean createdArtifact, String createdVersion) {
        OdcsProjectionResult projection;
        try {
            projection = projectOdcsContract(contract, contractId, rawGroupId);
            removeProjection(contractId, plan.dropped());
        } catch (RuntimeException e) {
            log.warn("Projection of ODCS contract {} failed; rolling back", contractId, e);
            if (createdArtifact) {
                storage.deleteArtifact(rawGroupId, contractId);
            } else {
                storage.deleteArtifactVersion(rawGroupId, contractId, createdVersion);
            }
            restoreSnapshots(contractId, plan.snapshots());
            // The cause is logged above; it can carry storage details that clients must not see
            throw new BadRequestException("The contract could not be projected onto its schemas and was not"
                    + " saved. See the server log for details.");
        }
        String details = contractId + " " + (contract.getInfo() != null ? contract.getInfo().getVersion() : "");
        for (GA target : plan.targets()) {
            if (artifactExists(target)) {
                contractAuditService.recordAction(target.getRawGroupIdWithNull(), target.getRawArtifactId(),
                        null, "CONTRACT_PROJECTED", securityIdentity.getPrincipal().getName(), details.trim());
            }
        }
        return projection;
    }

    private void restoreSnapshots(String contractId, List<OdcsProjectionEngine.Snapshot> snapshots) {
        for (OdcsProjectionEngine.Snapshot snapshot : snapshots) {
            try {
                odcsProjectionEngine.restore(contractId, snapshot);
            } catch (RuntimeException restoreError) {
                log.error("Could not restore the projection of ODCS contract {} on {}/{}; re-submit the"
                        + " contract", contractId, snapshot.groupId(), snapshot.artifactId(), restoreError);
            }
        }
    }

    /**
     * Removes the contract's projection from the given schema artifacts, skipping those that no
     * longer exist, and records it in each artifact's contract audit log.
     */
    private void removeProjection(String contractId, Set<GA> targets) {
        for (GA target : targets) {
            if (!artifactExists(target)) {
                continue;
            }
            odcsProjectionEngine.remove(contractId, target.getRawGroupIdWithNull(), target.getRawArtifactId());
            contractAuditService.recordAction(target.getRawGroupIdWithNull(), target.getRawArtifactId(), null,
                    "CONTRACT_REMOVED", securityIdentity.getPrincipal().getName(), contractId);
        }
    }

    private boolean artifactExists(GA ga) {
        try {
            storage.getArtifactMetaData(ga.getRawGroupIdWithNull(), ga.getRawArtifactId());
            return true;
        } catch (ArtifactNotFoundException e) {
            return false;
        }
    }

    /**
     * Parses a {@code schemas[].location} entry. A location that names no group is in the contract's
     * group, which is the default group when {@code rawGroupId} is {@code null}.
     */
    private static String[] parseLocation(String location, String rawGroupId) {
        return OdcsSchemaLocations.parse(location, new GroupId(rawGroupId).getRawGroupIdWithDefaultString());
    }

    /** The schema artifacts the contract's valid {@code schemas[].location} entries point at. */
    private static Set<GA> projectionTargets(OdcsContract contract, String rawGroupId) {
        Set<GA> targets = new LinkedHashSet<>();
        if (contract.getSchemas() == null) {
            return targets;
        }
        for (OdcsSchema schema : contract.getSchemas()) {
            if (schema.getLocation() == null || schema.getLocation().isBlank()) {
                continue;
            }
            String[] parsed = parseLocation(schema.getLocation(), rawGroupId);
            if (OdcsSchemaLocations.isValid(parsed)) {
                targets.add(new GA(parsed[0], parsed[1]));
            }
        }
        return targets;
    }

    private String createContractVersion(String rawGroupId, String contractId, String version, String data,
            List<ArtifactReferenceDto> references) {
        return storage.createArtifactVersion(rawGroupId, contractId, version,
                ArtifactType.ODCS_CONTRACT,
                contractContent(data, references),
                EditableVersionMetaDataDto.builder().build(),
                List.of(), false, false, null).getVersion();
    }

    private static ContentWrapperDto contractContent(String data, List<ArtifactReferenceDto> references) {
        return ContentWrapperDto.builder()
                .contentType(ContentTypes.APPLICATION_YAML)
                .content(ContentHandle.create(data))
                .references(references)
                .build();
    }

    /**
     * References to the schema artifacts the contract's {@code schemas[].location} entries point at,
     * so that the content can be dereferenced or rewritten on retrieval. Each reference is named after
     * the location text, which is what {@code OdcsContractDereferencer} looks up, and points at the
     * version the location names (the latest version when it names none). Locations that are invalid
     * or do not resolve to an existing version are skipped, as they are for projection.
     */
    private List<ArtifactReferenceDto> contractReferences(OdcsContract contract, String rawGroupId) {
        if (contract.getSchemas() == null) {
            return List.of();
        }
        Map<String, ArtifactReferenceDto> references = new LinkedHashMap<>();
        for (OdcsSchema schema : contract.getSchemas()) {
            String location = schema.getLocation();
            if (location == null || location.isBlank() || references.containsKey(location)) {
                continue;
            }
            String[] parsed = parseLocation(location, rawGroupId);
            if (!OdcsSchemaLocations.isValid(parsed)) {
                continue;
            }
            String targetVersion;
            try {
                targetVersion = OdcsSchemaLocations.resolveVersion(storage, location, parsed[0], parsed[1]);
            } catch (ArtifactNotFoundException | BranchNotFoundException | VersionNotFoundException e) {
                continue;
            }
            references.put(location, ArtifactReferenceDto.builder().name(location)
                    .groupId(new GroupId(parsed[0]).getRawGroupIdWithNull()).artifactId(parsed[1])
                    .version(targetVersion).build());
        }
        return new ArrayList<>(references.values());
    }

    /** The latest stored version of a contract, or {@code null} if the contract does not exist. */
    private OdcsContract latestStoredContract(String rawGroupId, String contractId) {
        GAV latest;
        try {
            // The order of getArtifactVersions is not defined: resolve the latest version explicitly
            latest = storage.getBranchTip(new GA(rawGroupId, contractId), BranchId.LATEST,
                    RetrievalBehavior.SKIP_DISABLED_LATEST);
        } catch (ArtifactNotFoundException | BranchNotFoundException | VersionNotFoundException e) {
            return null;
        }
        return storedContract(rawGroupId, contractId, latest.getRawVersionId());
    }

    private OdcsContract storedContract(String rawGroupId, String contractId, String version) {
        try {
            return odcsParser.parse(
                    storage.getArtifactVersionContent(rawGroupId, contractId, version).getContent().content());
        } catch (OdcsParseException e) {
            log.warn("Stored version {} of ODCS contract {} cannot be parsed", version, contractId, e);
            return null;
        }
    }

    private OdcsProjectionResult projectOdcsContract(OdcsContract contract,
            String contractId, String groupId) {
        if (contract.getSchemas() == null || contract.getSchemas().isEmpty()) {
            return OdcsProjectionResult.builder().build();
        }

        OdcsProjectionResult combined = OdcsProjectionResult.builder().build();
        for (OdcsSchema schema : contract.getSchemas()) {
            if (schema.getLocation() == null || schema.getLocation().isBlank()) {
                combined.addWarning("Schema without location: "
                        + (schema.getName() != null ? schema.getName() : "unnamed"));
                continue;
            }

            String[] parsed = parseLocation(schema.getLocation(), groupId);
            if (!OdcsSchemaLocations.isValid(parsed)) {
                combined.addWarning("Invalid schema location: " + schema.getLocation());
                continue;
            }

            if (!artifactExists(new GA(parsed[0], parsed[1]))) {
                combined.addWarning("Schema artifact not found: " + parsed[0]
                        + "/" + parsed[1] + ". Projection skipped.");
                continue;
            }
            // Any other failure propagates, so that the caller rolls the contract back
            OdcsProjectionResult r = odcsProjectionEngine.project(
                    contract, contractId, parsed[0], parsed[1]);
            combined.setRulesApplied(combined.getRulesApplied() + r.getRulesApplied());
            combined.setLabelsApplied(combined.getLabelsApplied() + r.getLabelsApplied());
            combined.setTagsApplied(combined.getTagsApplied() + r.getTagsApplied());
            combined.getWarnings().addAll(r.getWarnings());
        }
        return combined;
    }

    private OdcsContractResult toOdcsContractResult(String contractId, OdcsContract contract,
            OdcsProjectionResult projection) {
        OdcsProjectionSummary summary = new OdcsProjectionSummary();
        summary.setRulesApplied(projection.getRulesApplied());
        summary.setLabelsApplied(projection.getLabelsApplied());
        summary.setTagsApplied(projection.getTagsApplied());
        summary.setWarnings(projection.getWarnings());

        OdcsContractResult result = new OdcsContractResult();
        result.setContractId(contractId);
        result.setVersion(contract.getInfo() != null ? contract.getInfo().getVersion() : null);
        result.setProjection(summary);
        return result;
    }

    @Override
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Read)
    public String exportContractAsOdcs(String groupId, String artifactId) {

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);

        String rawGroupId = new GroupId(groupId).getRawGroupIdWithNull();
        var meta = storage.getArtifactMetaData(rawGroupId, artifactId);
        String contractId = ContractLabels.findContractId(meta.getLabels());
        if (contractId == null) {
            throw new jakarta.ws.rs.NotFoundException(
                    "No ODCS contract projected onto this artifact");
        }
        return odcsExporter.export(rawGroupId, artifactId, contractId);
    }

    // ========== Phase 4-5 Endpoints ==========

    @Override
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    public Response promoteContract(String groupId, String artifactId,
            InputStream data) {

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);

        JsonNode json;
        try {
            json = JSON_MAPPER.readTree(data);
        } catch (Exception e) {
            throw new BadRequestException("Invalid JSON: " + e.getMessage());
        }
        if (json == null || !json.has(CONTRACT_ID_PARAM) || !json.has("targetStage")) {
            throw new BadRequestException(
                    "Request must include contractId and targetStage");
        }

        String contractId = json.get(CONTRACT_ID_PARAM).asText();
        String targetStageStr = json.get("targetStage").asText();
        PromotionStage targetStage;
        try {
            targetStage = PromotionStage.valueOf(targetStageStr);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException(
                    "Invalid targetStage: " + targetStageStr
                            + ". Must be DEV, STAGE, or PROD.");
        }

        String rawGroupId = new GroupId(groupId).getRawGroupIdWithNull();
        PromotionStage previousStage = promotionService.currentStage(rawGroupId, artifactId, contractId);
        var result = promotionService.promote(rawGroupId, artifactId,
                contractId, targetStage);
        contractAuditService.recordAction(rawGroupId, artifactId, null, "PROMOTED",
                securityIdentity.getPrincipal().getName(),
                contractId + ": " + (previousStage != null ? previousStage.name() : "none") + " -> " + result.name());
        return Response.ok(Map.of("stage", result.name())).build();
    }

    @Override
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Read)
    public Response getContractQuality(String groupId, String artifactId,
            String contractId) {

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter(CONTRACT_ID_PARAM, contractId);

        String rawGroupId = new GroupId(groupId).getRawGroupIdWithNull();
        var score = qualityScoreCalculator.calculate(rawGroupId, artifactId,
                contractId);
        return Response.ok(Map.of(
                "overall", score.getOverall(),
                "completeness", score.getCompleteness(),
                "compliance", score.getCompliance(),
                "stability", score.getStability())).build();
    }

    @Override
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Read)
    @SuppressWarnings("unchecked")
    public Response executeContractRules(String groupId, String artifactId,
            String versionExpression, InputStream data) {

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);

        JsonNode json;
        try {
            json = JSON_MAPPER.readTree(data);
        } catch (Exception e) {
            throw new BadRequestException("Invalid JSON: " + e.getMessage());
        }
        if (json == null || !json.has("mode") || !json.has(RECORD_FIELD)) {
            throw new BadRequestException(
                    "Request must include mode and record");
        }

        String mode = json.get("mode").asText();
        Map<String, Object> record = JSON_MAPPER.convertValue(
                json.get(RECORD_FIELD), Map.class);

        String rawGroupId = new GroupId(groupId).getRawGroupIdWithNull();
        var gav = VersionExpressionParser.parse(
                new GA(rawGroupId, artifactId), versionExpression,
                (ga, branchId) -> storage.getBranchTip(ga, branchId,
                        RetrievalBehavior.ALL_STATES));

        var result = ruleExecutionService.execute(rawGroupId, artifactId,
                gav.getRawVersionId(), mode, record);

        var responseMap = new LinkedHashMap<String, Object>();
        responseMap.put("passed", result.isPassed());
        if (result.getTransformedRecord() != null) {
            responseMap.put("transformedRecord", result.getTransformedRecord());
        }
        responseMap.put("violations", result.getViolations());
        responseMap.put("executedRules", result.getExecutedRules());
        responseMap.put("failedRules", result.getFailedRules());
        return Response.ok(responseMap).build();
    }

    // ========== Contract Audit Log Endpoint ==========

    @Override
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Read)
    public Response getContractAuditLog(String groupId, String artifactId,
            BigInteger offset, BigInteger limit) {

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);

        int off = offset != null ? normalizeOffset(offset) : 0;
        int lim = limit != null ? Math.min(normalizeLimitUnbounded(limit), 500) : 20;

        String rawGroupId = new GroupId(groupId).getRawGroupIdWithNull();
        var entries = contractAuditService.getAuditLog(rawGroupId, artifactId, off, lim);

        var result = entries.stream().map(e -> {
            var map = new LinkedHashMap<String, Object>();
            map.put("auditId", e.getAuditId());
            map.put(GROUP_ID_PARAM, e.getGroupId());
            map.put(ARTIFACT_ID_PARAM, e.getArtifactId());
            map.put(VERSION_PARAM, e.getVersion());
            map.put("action", e.getAction());
            map.put("principal", e.getPrincipal());
            map.put("details", e.getDetails());
            map.put("createdOn", e.getCreatedOn() != null ? e.getCreatedOn().toInstant().toString() : null);
            return map;
        }).toList();

        return Response.ok(result).build();
    }

    // ========== Migration Endpoint ==========

    @Override
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Read)
    @SuppressWarnings("unchecked")
    public Response migrateContractRecord(String groupId, String artifactId,
            InputStream data) {

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);

        JsonNode json;
        try {
            json = JSON_MAPPER.readTree(data);
        } catch (Exception e) {
            throw new BadRequestException("Invalid JSON: " + e.getMessage());
        }
        if (json == null || !json.has("fromVersion") || !json.has("toVersion")
                || !json.has(RECORD_FIELD)) {
            throw new BadRequestException(
                    "Request must include fromVersion, toVersion, and record");
        }

        String fromVersion = json.get("fromVersion").asText();
        String toVersion = json.get("toVersion").asText();
        Map<String, Object> record = JSON_MAPPER.convertValue(
                json.get(RECORD_FIELD), Map.class);

        String rawGroupId = new GroupId(groupId).getRawGroupIdWithNull();

        var result = migrationRuleService.executeMigration(
                rawGroupId, artifactId, fromVersion, toVersion, record);

        var responseMap = new LinkedHashMap<String, Object>();
        responseMap.put("passed", result.isPassed());
        if (result.getTransformedRecord() != null) {
            responseMap.put("transformedRecord", result.getTransformedRecord());
        }
        responseMap.put("violations", result.getViolations());
        responseMap.put("executedRules", result.getExecutedRules());
        responseMap.put("failedRules", result.getFailedRules());
        return Response.ok(responseMap).build();
    }

    // ========== Compatibility Group Endpoints ==========

    @Override
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Read)
    public Response getCompatibilityGroup(String groupId, String artifactId,
            String contractId) {

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);
        ParameterValidationUtils.requireParameter(CONTRACT_ID_PARAM, contractId);

        String rawGroupId = new GroupId(groupId).getRawGroupIdWithNull();
        String group = compatibilityGroupService.getCompatibilityGroup(
                rawGroupId, artifactId, contractId);

        var responseMap = new LinkedHashMap<String, Object>();
        responseMap.put(COMPATIBILITY_GROUP_FIELD, group);
        return Response.ok(responseMap).build();
    }

    @Override
    @Audited
    @Authorized(style = AuthorizedStyle.GroupAndArtifact, level = AuthorizedLevel.Write)
    @SuppressWarnings("unchecked")
    public void setCompatibilityGroup(String groupId, String artifactId,
            InputStream data) {

        ParameterValidationUtils.requireParameter(GROUP_ID_PARAM, groupId);
        ParameterValidationUtils.requireParameter(ARTIFACT_ID_PARAM, artifactId);

        JsonNode json;
        try {
            json = JSON_MAPPER.readTree(data);
        } catch (Exception e) {
            throw new BadRequestException("Invalid JSON: " + e.getMessage());
        }
        if (json == null || !json.has(CONTRACT_ID_PARAM) || !json.has(COMPATIBILITY_GROUP_FIELD)) {
            throw new BadRequestException(
                    "Request must include contractId and compatibilityGroup");
        }

        String contractId = json.get(CONTRACT_ID_PARAM).asText();
        String compatGroup = json.get(COMPATIBILITY_GROUP_FIELD).asText();
        String rawGroupId = new GroupId(groupId).getRawGroupIdWithNull();

        compatibilityGroupService.setCompatibilityGroup(
                rawGroupId, artifactId, contractId, compatGroup);
        contractAuditService.recordAction(rawGroupId, artifactId, null, "COMPATIBILITY_GROUP_SET",
                securityIdentity.getPrincipal().getName(), contractId + ": " + compatGroup);
    }
}
