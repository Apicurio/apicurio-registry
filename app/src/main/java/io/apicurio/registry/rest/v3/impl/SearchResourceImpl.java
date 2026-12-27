package io.apicurio.registry.rest.v3.impl;

import io.apicurio.registry.rest.v3.SearchResource;

import io.apicurio.registry.auth.Authorized;
import io.apicurio.registry.auth.AuthorizedLevel;
import io.apicurio.registry.auth.AuthorizedStyle;
import io.apicurio.registry.auth.ISearchAuthorizer;
import io.apicurio.registry.content.ContentHandle;
import io.apicurio.registry.content.TypedContent;
import io.apicurio.registry.contracts.ContractLabels;
import io.apicurio.registry.federation.FederatedSearchCallers;
import io.apicurio.registry.federation.FederatedSearchService;
import io.apicurio.registry.federation.FederationConfig;
import io.apicurio.registry.federation.PeerQuery;
import io.apicurio.registry.logging.Logged;
import io.apicurio.registry.metrics.OTelMetricsProvider;
import io.apicurio.registry.metrics.health.liveness.ResponseErrorLivenessCheck;
import io.apicurio.registry.metrics.health.readiness.ResponseTimeoutReadinessCheck;
import io.apicurio.registry.model.GroupId;
import io.apicurio.registry.rest.MissingRequiredParameterException;
import io.apicurio.registry.rest.ParameterValidationUtils;
import io.apicurio.registry.rest.v3.beans.ArtifactSearchResults;
import io.apicurio.registry.rest.v3.beans.ArtifactSortBy;
import io.apicurio.registry.rest.v3.beans.ContractRule;
import io.apicurio.registry.rest.v3.beans.ContractRuleSearchResult;
import io.apicurio.registry.rest.v3.beans.FederatedAgentSearchResults;
import io.apicurio.registry.rest.v3.beans.GroupSearchResults;
import io.apicurio.registry.rest.v3.beans.GroupSortBy;
import io.apicurio.registry.rest.v3.beans.Params;
import io.apicurio.registry.rest.v3.beans.SortOrder;
import io.apicurio.registry.rest.v3.beans.VersionSearchResults;
import io.apicurio.registry.rest.v3.beans.VersionSortBy;
import io.apicurio.registry.storage.RegistryStorage;
import io.apicurio.registry.storage.dto.ArtifactSearchResultsDto;
import io.apicurio.registry.storage.dto.ContractRuleDto;
import io.apicurio.registry.storage.dto.ContractRuleWithCoordinatesDto;
import io.apicurio.registry.storage.dto.GroupSearchResultsDto;
import io.apicurio.registry.storage.dto.OrderBy;
import io.apicurio.registry.storage.dto.OrderDirection;
import io.apicurio.registry.storage.dto.SearchFilter;
import io.apicurio.registry.storage.dto.VersionSearchResultsDto;
import io.apicurio.registry.storage.impl.sql.RegistryStorageContentUtils;
import io.apicurio.registry.cdi.Current;
import io.apicurio.registry.extensions.AgentSearchHandler;
import io.apicurio.registry.types.VersionState;
import io.apicurio.registry.types.provider.ArtifactTypeUtilProviderFactory;
import io.apicurio.registry.utils.StringUtil;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.interceptor.Interceptors;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Context;

import java.io.InputStream;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@ApplicationScoped
@Interceptors({ ResponseErrorLivenessCheck.class, ResponseTimeoutReadinessCheck.class })
@Logged
public class SearchResourceImpl implements SearchResource {

    private static final String EMPTY_CONTENT_ERROR_MESSAGE = "Empty content is not allowed.";
    private static final String CANONICAL_QUERY_PARAM_ERROR_MESSAGE = "When setting 'canonical' to 'true', the 'artifactType' query parameter is also required.";
    private static final String CONTRACT_LABEL_PREFIX = "contract.*";
    private static final int DEFAULT_PER_SOURCE_LIMIT = 20;

    @Inject
    @Current
    RegistryStorage storage;

    @Inject
    OTelMetricsProvider otelMetrics;

    @Context
    HttpServletRequest request;

    @Inject
    RegistryStorageContentUtils contentUtils;

    @Inject
    ISearchAuthorizer searchAuthorizer;

    @Inject
    SearchResultPermissions searchResultPermissions;

    @Inject
    FederationConfig federationConfig;

    @Inject
    FederatedSearchService federatedSearch;

    @Inject
    FederatedSearchCallers federatedSearchCallers;

    @Inject
    Instance<AgentSearchHandler> agentSearch;

    @Inject
    ArtifactTypeUtilProviderFactory factory;

    private void validateArtifactType(Boolean canonical, String artifactType) {
        if (Boolean.TRUE.equals(canonical) && artifactType != null
                && !factory.getAllArtifactTypes().contains(artifactType)) {
            throw new BadRequestException("Unknown artifact type: " + artifactType);
        }
    }

    private static SearchFilter parseLabelFilter(String prop) {
        int delimiterIndex = prop.lastIndexOf(":");
        if (delimiterIndex == 0) {
            throw new BadRequestException(
                    "label search filter incorrectly formatted, missing left side of ':' delimiter");
        }
        String labelKey;
        String labelValue;
        if (delimiterIndex < 0) {
            labelKey = prop;
            labelValue = null;
        } else if (delimiterIndex == (prop.length() - 1)) {
            labelKey = prop.substring(0, delimiterIndex);
            labelValue = null;
        } else {
            labelKey = prop.substring(0, delimiterIndex);
            labelValue = prop.substring(delimiterIndex + 1);
        }
        return SearchFilter.ofLabel(labelKey, labelValue);
    }

    private static void addLabelFilters(Set<SearchFilter> filters, List<String> labels) {
        if (labels != null && !labels.isEmpty()) {
            labels.stream().filter(prop -> prop != null && !prop.isBlank())
                    .map(SearchResourceImpl::parseLabelFilter)
                    .forEach(filters::add);
        }
    }

    private static void addIdFilters(Set<SearchFilter> filters, Long globalId, Long contentId) {
        if (globalId != null && globalId > 0) {
            filters.add(SearchFilter.ofGlobalId(globalId));
        }
        if (contentId != null && contentId > 0) {
            filters.add(SearchFilter.ofContentId(contentId));
        }
    }

    private static void addNameFilter(Set<SearchFilter> filters, String name, Boolean nameCaseInsensitive) {
        if (!StringUtil.isEmpty(name)) {
            filters.add(Boolean.TRUE.equals(nameCaseInsensitive) ? SearchFilter.ofNameCaseInsensitive(name)
                    : SearchFilter.ofName(name));
        }
    }

    private static void addStateContentStructureFilters(Set<SearchFilter> filters, VersionState state,
            String content, String structure) {
        if (state != null) {
            filters.add(SearchFilter.ofState(state));
        }
        if (!StringUtil.isEmpty(content)) {
            filters.add(SearchFilter.ofContent(content));
        }
        if (!StringUtil.isEmpty(structure)) {
            filters.add(SearchFilter.ofStructure(structure));
        }
    }

    /**
     * @see io.apicurio.registry.rest.v3.SearchResource#searchFederatedAgents(String, List, List, List, List, BigInteger)
     */
    @Override
    @Authorized(style = AuthorizedStyle.None, level = AuthorizedLevel.Read)
    public FederatedAgentSearchResults searchFederatedAgents(String name, List<String> skill,
            List<String> capability, List<String> inputMode, List<String> outputMode,
            BigInteger perSourceLimit) {
        federationConfig.requireEnabled();
        if (!agentSearch.isResolvable()) {
            throw new NotFoundException("Agent search is not available");
        }
        if (request.getHeader(FederatedSearchService.HOP_HEADER) != null) {
            throw new BadRequestException("A federated search cannot be forwarded: the request carries the "
                    + FederatedSearchService.HOP_HEADER + " header.");
        }
        if (perSourceLimit != null && perSourceLimit.signum() <= 0) {
            throw new BadRequestException("perSourceLimit must be at least 1.");
        }
        // Above the server's maximum, the maximum is used, as documented.
        int maxLimit = federationConfig.getSearchPerSourceLimitMax();
        int limit = perSourceLimit == null ? Math.min(DEFAULT_PER_SOURCE_LIMIT, maxLimit)
            : perSourceLimit.min(BigInteger.valueOf(maxLimit)).intValue();
        PeerQuery query = new PeerQuery(name, skill, capability, inputMode, outputMode, limit);
        return federatedSearch.search(query, federatedSearchCallers.current(request.getRemoteAddr()),
                (localLimit, checkpoint) -> agentSearch.get().searchAgents(name, skill, capability, inputMode,
                        outputMode, 0, localLimit, false, checkpoint));
    }

    @Override
    @Authorized(style = AuthorizedStyle.None, level = AuthorizedLevel.Read)
    public ArtifactSearchResults searchArtifacts(String name, BigInteger offset, BigInteger limit,
            SortOrder order, ArtifactSortBy orderby, List<String> labels, String description, String groupId,
            Long globalId, Long contentId, String artifactId, String artifactType, Boolean nameCaseInsensitive,
            Boolean skipCount) {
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
        final OrderDirection oDir = (order == null || order == SortOrder.asc) ? OrderDirection.asc
            : OrderDirection.desc;

        Set<SearchFilter> filters = new HashSet<SearchFilter>();
        addNameFilter(filters, name, nameCaseInsensitive);
        if (!StringUtil.isEmpty(description)) {
            filters.add(SearchFilter.ofDescription(description));
        }
        if (!StringUtil.isEmpty(groupId)) {
            filters.add(SearchFilter.ofGroupId(new GroupId(groupId).getRawGroupIdWithNull()));
        }
        if (!StringUtil.isEmpty(artifactId)) {
            filters.add(SearchFilter.ofArtifactId(artifactId));
        }
        if (!StringUtil.isEmpty(artifactType)) {
            filters.add(SearchFilter.ofArtifactType(artifactType));
        }

        addLabelFilters(filters, labels);
        addIdFilters(filters, globalId, contentId);

        ArtifactSearchResultsDto results = searchAuthorizer.searchArtifacts(filters, oBy, oDir, ParameterValidationUtils.normalizeOffset(offset),
                ParameterValidationUtils.normalizeLimit(limit), skipCount != null && skipCount);
        otelMetrics.recordSearchRequest("artifacts");
        return searchResultPermissions.addTo(V3ApiUtil.dtoToSearchResults(results));
    }

    @Override
    @Authorized(style = AuthorizedStyle.None, level = AuthorizedLevel.Read)
    public ArtifactSearchResults searchArtifactsByContent(Boolean canonical, String artifactType,
            String groupId, BigInteger offset, BigInteger limit, SortOrder order, ArtifactSortBy orderby,
            Boolean skipCount, InputStream data) {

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

        if (canonical == null) {
            canonical = Boolean.FALSE;
        }
        ContentHandle content = ContentHandle.create(data);
        if (content.bytes().length == 0) {
            throw new BadRequestException(EMPTY_CONTENT_ERROR_MESSAGE);
        }
        String ct = getContentType();
        TypedContent typedContent = TypedContent.create(content, ct);

        validateArtifactType(canonical, artifactType);

        Set<SearchFilter> filters = new HashSet<SearchFilter>();
        if (canonical && artifactType != null) {
            String canonicalHash = contentUtils.getCanonicalContentHash(typedContent, artifactType, null,
                    null);
            filters.add(SearchFilter.ofCanonicalHash(canonicalHash));
        } else if (!canonical) {
            String contentHash = content.getSha256Hash();
            filters.add(SearchFilter.ofContentHash(contentHash));
        } else {
            throw new BadRequestException(CANONICAL_QUERY_PARAM_ERROR_MESSAGE);
        }
        if (!StringUtil.isEmpty(groupId)) {
            filters.add(SearchFilter.ofGroupId(new GroupId(groupId).getRawGroupIdWithNull()));
        }

        ArtifactSearchResultsDto results = searchAuthorizer.searchArtifacts(filters, oBy, oDir, ParameterValidationUtils.normalizeOffset(offset),
                ParameterValidationUtils.normalizeLimit(limit), skipCount != null && skipCount);
        otelMetrics.recordSearchRequest("artifactsByContent");
        return searchResultPermissions.addTo(V3ApiUtil.dtoToSearchResults(results));
    }

    @Override
    @Authorized(style = AuthorizedStyle.None, level = AuthorizedLevel.Read)
    public GroupSearchResults searchGroups(BigInteger offset, BigInteger limit, SortOrder order,
            GroupSortBy orderby, List<String> labels, String description, String groupId) {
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

        Set<SearchFilter> filters = new HashSet<SearchFilter>();
        if (!StringUtil.isEmpty(groupId)) {
            filters.add(SearchFilter.ofGroupId(groupId));
        }
        if (!StringUtil.isEmpty(description)) {
            filters.add(SearchFilter.ofDescription(description));
        }

        if (labels != null && !labels.isEmpty()) {
            labels.stream().filter(prop -> prop != null && !prop.isBlank())
                    .map(SearchResourceImpl::parseLabelFilter)
                    .forEach(filters::add);
        }

        GroupSearchResultsDto results = searchAuthorizer.searchGroups(filters, oBy, oDir, ParameterValidationUtils.normalizeOffset(offset),
                ParameterValidationUtils.normalizeLimit(limit));
        otelMetrics.recordSearchRequest("groups");
        return searchResultPermissions.addTo(V3ApiUtil.dtoToSearchResults(results));
    }

    @Override
    @Authorized(style = AuthorizedStyle.None, level = AuthorizedLevel.Read)
    public VersionSearchResults searchVersions(String version, BigInteger offset, BigInteger limit,
            SortOrder order, VersionSortBy orderby, List<String> labels, String description, String groupId,
            Long globalId, Long contentId, String artifactId, String name, VersionState state,
            String artifactType, String content, String structure, Boolean nameCaseInsensitive,
            Boolean skipCount) {
        if (orderby == null) {
            orderby = VersionSortBy.globalId;
        }
        if (offset == null) {
            offset = BigInteger.valueOf(0);
        }
        if (limit == null) {
            limit = BigInteger.valueOf(20);
        }

        final OrderBy oBy = OrderBy.valueOf(orderby.name());
        final OrderDirection oDir = (order == null || order == SortOrder.asc) ? OrderDirection.asc
            : OrderDirection.desc;

        Set<SearchFilter> filters = new HashSet<SearchFilter>();
        if (!StringUtil.isEmpty(groupId)) {
            filters.add(SearchFilter.ofGroupId(new GroupId(groupId).getRawGroupIdWithNull()));
        }
        if (!StringUtil.isEmpty(artifactId)) {
            filters.add(SearchFilter.ofArtifactId(artifactId));
        }
        if (!StringUtil.isEmpty(version)) {
            filters.add(SearchFilter.ofVersion(version));
        }
        addNameFilter(filters, name, nameCaseInsensitive);
        if (!StringUtil.isEmpty(description)) {
            filters.add(SearchFilter.ofDescription(description));
        }
        if (!StringUtil.isEmpty(artifactType)) {
            filters.add(SearchFilter.ofArtifactType(artifactType));
        }
        addLabelFilters(filters, labels);
        addIdFilters(filters, globalId, contentId);
        addStateContentStructureFilters(filters, state, content, structure);

        VersionSearchResultsDto results = searchAuthorizer.searchVersions(filters, oBy, oDir, ParameterValidationUtils.normalizeOffset(offset),
                ParameterValidationUtils.normalizeLimit(limit), skipCount != null && skipCount);
        otelMetrics.recordSearchRequest("versions");
        return searchResultPermissions.addTo(V3ApiUtil.dtoToSearchResults(results));
    }

    @Override
    @Authorized(style = AuthorizedStyle.None, level = AuthorizedLevel.Read)
    public VersionSearchResults searchVersionsByContent(Boolean canonical, String artifactType,
            BigInteger offset, BigInteger limit, SortOrder order, VersionSortBy orderby, String groupId,
            String artifactId, VersionState state, Boolean skipCount, InputStream data) {

        if (orderby == null) {
            orderby = VersionSortBy.globalId;
        }
        if (offset == null) {
            offset = BigInteger.valueOf(0);
        }
        if (limit == null) {
            limit = BigInteger.valueOf(20);
        }

        final OrderBy oBy = OrderBy.valueOf(orderby.name());
        final OrderDirection oDir = (order == null || order == SortOrder.asc) ? OrderDirection.asc
            : OrderDirection.desc;

        Set<SearchFilter> filters = new HashSet<SearchFilter>();
        if (!StringUtil.isEmpty(groupId)) {
            filters.add(SearchFilter.ofGroupId(new GroupId(groupId).getRawGroupIdWithNull()));
        }
        if (!StringUtil.isEmpty(artifactId)) {
            filters.add(SearchFilter.ofArtifactId(artifactId));
        }
        if (state != null) {
            filters.add(SearchFilter.ofState(state));
        }

        if (canonical == null) {
            canonical = Boolean.FALSE;
        }
        ContentHandle content = ContentHandle.create(data);
        if (content.bytes().length == 0) {
            throw new BadRequestException(EMPTY_CONTENT_ERROR_MESSAGE);
        }
        String ct = getContentType();
        TypedContent typedContent = TypedContent.create(content, ct);

        validateArtifactType(canonical, artifactType);

        if (canonical && artifactType != null) {
            String canonicalHash = contentUtils.getCanonicalContentHash(typedContent, artifactType, null,
                    null);
            filters.add(SearchFilter.ofCanonicalHash(canonicalHash));
        } else if (!canonical) {
            String contentHash = content.getSha256Hash();
            filters.add(SearchFilter.ofContentHash(contentHash));
        } else {
            throw new BadRequestException(CANONICAL_QUERY_PARAM_ERROR_MESSAGE);
        }

        VersionSearchResultsDto results = searchAuthorizer.searchVersions(filters, oBy, oDir, ParameterValidationUtils.normalizeOffset(offset),
                ParameterValidationUtils.normalizeLimit(limit), skipCount != null && skipCount);
        otelMetrics.recordSearchRequest("versionsByContent");
        return searchResultPermissions.addTo(V3ApiUtil.dtoToSearchResults(results));
    }

    @Override
    @Authorized(style = AuthorizedStyle.None, level = AuthorizedLevel.Read)
    public List<ContractRuleSearchResult> searchContractRulesByTag(String tag) {
        if (tag == null || tag.isBlank()) {
            throw new MissingRequiredParameterException("tag");
        }
        List<ContractRuleWithCoordinatesDto> results = storage.getContractRulesByTag(tag);
        otelMetrics.recordSearchRequest("contractRules");
        return results.stream()
                .filter(dto -> searchAuthorizer.canReadArtifact(dto.getGroupId(), dto.getArtifactId()))
                .map(this::toContractRuleSearchResult)
                .collect(Collectors.toList());
    }

    private ContractRuleSearchResult toContractRuleSearchResult(
            ContractRuleWithCoordinatesDto dto) {
        ContractRuleSearchResult result = new ContractRuleSearchResult();
        result.setGroupId(dto.getGroupId());
        result.setArtifactId(dto.getArtifactId());
        result.setGlobalId(dto.getGlobalId());
        if (dto.getRuleCategory() != null) {
            result.setRuleCategory(
                    ContractRuleSearchResult.RuleCategory.fromValue(dto.getRuleCategory()));
        }
        ContractRuleDto ruleDto = dto.getRule();
        ContractRule rule = new ContractRule();
        rule.setName(ruleDto.getName());
        if (ruleDto.getKind() != null) {
            rule.setKind(ContractRule.Kind.fromValue(ruleDto.getKind().name()));
        }
        rule.setType(ruleDto.getType());
        if (ruleDto.getMode() != null) {
            rule.setMode(ContractRule.Mode.fromValue(ruleDto.getMode().name()));
        }
        rule.setExpr(ruleDto.getExpr());
        if (ruleDto.getParams() != null) {
            Params params = new Params();
            ruleDto.getParams().forEach(params::setAdditionalProperty);
            rule.setParams(params);
        }
        if (ruleDto.getTags() != null) {
            rule.setTags(new ArrayList<>(ruleDto.getTags()));
        }
        if (ruleDto.getOnSuccess() != null) {
            rule.setOnSuccess(ContractRule.OnSuccess.fromValue(ruleDto.getOnSuccess().name()));
        }
        if (ruleDto.getOnFailure() != null) {
            rule.setOnFailure(ContractRule.OnFailure.fromValue(ruleDto.getOnFailure().name()));
        }
        rule.setDisabled(ruleDto.isDisabled());
        result.setRule(rule);
        return result;
    }

    @Override
    @Authorized(style = AuthorizedStyle.None, level = AuthorizedLevel.Read)
    public ArtifactSearchResults searchContracts(String status, String ownerTeam,
            String compatibilityGroup, BigInteger offset, BigInteger limit,
            SortOrder order, String orderby) {

        if (offset == null) {
            offset = BigInteger.valueOf(0);
        }
        if (limit == null) {
            limit = BigInteger.valueOf(20);
        }

        final OrderBy oBy = toContractOrderBy(orderby);
        final OrderDirection oDir = (order == null || order == SortOrder.desc)
                ? OrderDirection.desc : OrderDirection.asc;

        Set<SearchFilter> filters = new HashSet<>();

        // Contract metadata is stored in labels within the reserved "contract.*" namespace.
        // The key is "contract.{suffix}" when no contract id has been assigned yet (e.g.
        // "contract.status"), or "contract.{contractId}.{suffix}" once a contract id exists
        // (e.g. "contract.myid.status"). The trailing "*" is required for a prefix match
        // covering both forms, since the SQL layer only treats "*" as a wildcard. Without it
        // the filter becomes an exact match on "contract." and never matches anything.
        filters.add(SearchFilter.ofLabel(CONTRACT_LABEL_PREFIX));

        // Suffix filters match the label key by suffix. "contract.*" + suffix becomes
        // "contract.%{suffix}" in SQL, where "%" covers the optional "{contractId}." segment
        // (and the empty string), so both label forms above are matched.
        if (!StringUtil.isEmpty(status)) {
            filters.add(SearchFilter.ofLabel(CONTRACT_LABEL_PREFIX + ContractLabels.SUFFIX_STATUS, status));
        }
        if (!StringUtil.isEmpty(ownerTeam)) {
            filters.add(SearchFilter.ofLabel(CONTRACT_LABEL_PREFIX + ContractLabels.SUFFIX_OWNER_TEAM, ownerTeam));
        }
        if (!StringUtil.isEmpty(compatibilityGroup)) {
            filters.add(SearchFilter.ofLabel(
                    CONTRACT_LABEL_PREFIX + ContractLabels.SUFFIX_COMPATIBILITY_GROUP, compatibilityGroup));
        }

        ArtifactSearchResultsDto results = searchAuthorizer.searchArtifacts(filters, oBy, oDir,
                ParameterValidationUtils.normalizeOffset(offset), ParameterValidationUtils.normalizeLimit(limit),
                false);
        otelMetrics.recordSearchRequest("contracts");
        return searchResultPermissions.addTo(V3ApiUtil.dtoToSearchResults(results));
    }

    /**
     * Maps the {@code orderby} query parameter of {@code searchContracts} to a storage sort field. The
     * parameter is a plain string in the API definition, so values outside the documented enum are
     * rejected here instead of failing later in the storage layer.
     */
    private static OrderBy toContractOrderBy(String orderby) {
        if (orderby == null) {
            return OrderBy.createdOn;
        }
        return switch (orderby) {
            case "name" -> OrderBy.name;
            case "createdOn" -> OrderBy.createdOn;
            case "modifiedOn" -> OrderBy.modifiedOn;
            default -> throw new BadRequestException(
                    "Invalid 'orderby' value. Allowed values are: name, createdOn, modifiedOn.");
        };
    }

    /**
     * Make sure this is ONLY used when request instance is active. e.g. in actual http request
     */
    private String getContentType() {
        return request.getContentType();
    }
}
