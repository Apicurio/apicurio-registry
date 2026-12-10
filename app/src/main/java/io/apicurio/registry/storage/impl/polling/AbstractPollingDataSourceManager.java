package io.apicurio.registry.storage.impl.polling;

import io.apicurio.common.apps.config.DynamicConfigPropertyDto;
import io.apicurio.registry.content.ContentHandle;
import io.apicurio.registry.content.TypedContent;
import io.apicurio.registry.rules.RulesService;
import io.apicurio.registry.content.util.ContentTypeUtil;
import io.apicurio.registry.federation.PeerAddressPolicy;
import io.apicurio.registry.storage.RegistryStorage;
import io.apicurio.registry.storage.error.InvalidArtifactTypeException;
import io.apicurio.registry.storage.impl.polling.format.FormatVersion;
import io.apicurio.registry.storage.impl.polling.model.Any;
import io.apicurio.registry.storage.impl.polling.model.Type;
import io.apicurio.registry.storage.impl.polling.model.v0.Artifact;
import io.apicurio.registry.storage.impl.polling.model.v0.ConfigurationProperty;
import io.apicurio.registry.storage.impl.polling.model.v0.Content;
import io.apicurio.registry.storage.impl.polling.model.v0.Group;
import io.apicurio.registry.storage.impl.polling.model.v0.Peer;
import io.apicurio.registry.storage.impl.polling.model.v0.Registry;
import io.apicurio.registry.storage.impl.polling.model.v0.Rule;
import io.apicurio.registry.storage.impl.polling.model.v0.Version;
import io.apicurio.registry.storage.dto.ArtifactReferenceDto;
import io.apicurio.registry.storage.dto.PeerDto;
import io.apicurio.registry.storage.impl.sql.RegistryContentUtils;
import io.apicurio.registry.storage.impl.sql.RegistryStorageContentUtils;
import io.apicurio.registry.types.ContentTypes;
import io.apicurio.registry.types.provider.ArtifactTypeUtilProviderFactory;
import io.apicurio.registry.util.ArtifactTypeUtil;
import io.apicurio.registry.types.RuleType;
import io.apicurio.registry.types.VersionState;
import io.apicurio.registry.utils.impexp.v3.ArtifactEntity;
import io.apicurio.registry.utils.impexp.v3.ArtifactRuleEntity;
import io.apicurio.registry.utils.impexp.v3.ArtifactVersionEntity;
import io.apicurio.registry.utils.impexp.v3.BranchEntity;
import io.apicurio.registry.model.BranchId;
import io.apicurio.registry.model.GroupId;
import io.apicurio.registry.utils.impexp.v3.ContentEntity;
import io.apicurio.registry.utils.impexp.v3.GlobalRuleEntity;
import io.apicurio.registry.utils.impexp.v3.GroupEntity;
import io.apicurio.registry.utils.impexp.v3.GroupRuleEntity;
import jakarta.inject.Inject;
import org.slf4j.Logger;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/**
 * Abstract base class for {@link PollingDataSourceManager} implementations that share the
 * same file processing logic (settings, global rules, artifacts, groups, content).
 * Subclasses only need to implement data-source-specific methods (start, poll,
 * commitChange, getPreviousMarker) and provide the registry ID and commit time.
 */
public abstract class AbstractPollingDataSourceManager<MARKER extends SourceMarker> implements PollingDataSourceManager<MARKER> {

    private static final String DEFAULT_GROUP_ID = "default";

    @Inject
    Logger log;

    @Inject
    RegistryStorageContentUtils utils;

    @Inject
    RulesService rulesService;

    @Inject
    PeerAddressPolicy peerAddressPolicy;

    @Inject
    ArtifactTypeUtilProviderFactory artifactTypeProviderFactory;

    private PollingStorageConfig pollingConfig;

    /**
     * This method MUST be called from the subclass.
     */
    public void start(PollingStorageConfig config) {
        pollingConfig = config;
    }

    @Override
    public PollingProcessingResult process(RegistryStorage storage, PollingResult<MARKER> pollResult) throws Exception {
        ProcessingState state = new ProcessingState(pollingConfig, storage);

        state.setCommitTime(pollResult.getMarker().getCommitTime());

        for (PollingDataFile file : pollResult.getFiles()) {
            state.index(file);
        }
        warnAboutDeprecatedFormatVersions(state);

        log.debug("Processing {} files", state.getPathIndex().size());
        processFiles(state);

        // Validate loaded data against configured rules (before blue-green swap)
        if (state.isSuccessful()) {
            var validator = new PollingDataValidator(rulesService);
            validator.validate(state, storage, pollingConfig);
        }

        // Report unprocessed files - distinguish between expected (content/data files) and unexpected
        var unprocessedRegistryFiles = state.getPathIndex().values().stream()
                .filter(f -> !f.isProcessed() && pollingConfig.isMetadataFile(f.getPath()))
                .map(PollingDataFile::getPath)
                .collect(Collectors.toList());
        var unprocessedOtherFiles = state.getPathIndex().values().stream()
                .filter(f -> !f.isProcessed() && !pollingConfig.isMetadataFile(f.getPath()))
                .map(PollingDataFile::getPath)
                .collect(Collectors.toList());

        if (!unprocessedRegistryFiles.isEmpty()) {
            log.warn("{} registry metadata file(s) were not processed: {}",
                    unprocessedRegistryFiles.size(), unprocessedRegistryFiles);
        }
        if (!unprocessedOtherFiles.isEmpty()) {
            log.debug("{} non-registry file(s) were not processed (expected for content/data files): {}",
                    unprocessedOtherFiles.size(), unprocessedOtherFiles);
        }

        if (state.isSuccessful()) {
            log.info("Processing complete: {} groups, {} artifacts, {} versions loaded",
                    state.getGroupCount(), state.getArtifactCount(), state.getVersionCount());
        } else {
            log.error("Processing failed with {} error(s)", state.getErrors().size());
        }
        return state.getResult();
    }

    /**
     * Logs one warning per load for each deprecated data format version in use, with the number of
     * files and an example path, rather than one warning per file: every change re-reads every file.
     */
    // Package-private so a unit test can call it directly with a prepared ProcessingState.
    void warnAboutDeprecatedFormatVersions(ProcessingState state) {
        Map<FormatVersion, List<String>> deprecated = new TreeMap<>();
        for (PollingDataFile file : state.getPathIndex().values()) {
            file.getAny().map(Any::getFormatVersion)
                    .filter(v -> v.status() == FormatVersion.Status.DEPRECATED)
                    .ifPresent(v -> deprecated.computeIfAbsent(v, k -> new ArrayList<>()).add(file.getPath()));
        }
        deprecated.forEach((version, paths) -> {
            Collections.sort(paths);
            log.warn("{} metadata file(s) (for example {}) use the GitOps data format version {}, which is"
                            + " deprecated since {} and will be removed in a future release. Convert them to version"
                            + " {}: change $type from '<kind>-{}' to '<kind>-{}', for example '{}'.",
                    paths.size(), paths.get(0), version.id(), version.deprecatedIn(), FormatVersion.current().id(),
                    version.id(), FormatVersion.current().id(), Type.ARTIFACT.getType());
        });
    }

    /**
     * Checks whether an entity with a registryIds list should be loaded by this registry instance.
     * If registryIds is null or empty, the entity is loaded by any registry (simple setups).
     */
    private boolean matchesRegistryId(List<String> registryIds) {
        return registryIds == null || registryIds.isEmpty() || registryIds.contains(pollingConfig.getRegistryId());
    }

    private void processFiles(ProcessingState state) {
        // Find the Registry config matching our registry ID
        for (PollingDataFile file : state.fromTypeIndex(Type.REGISTRY)) {
            Registry registry = file.getEntityUnchecked();
            if (pollingConfig.getRegistryId().equals(registry.getRegistryId())) {
                state.setCurrentRegistry(registry);
                file.setProcessed(true);
            }
        }

        if (state.getCurrentRegistry() != null) {
            processConfigurationProperties(state);
            processGlobalRules(state);
            processPeers(state);

            for (PollingDataFile groupFile : state.fromTypeIndex(Type.GROUP)) {
                Group group = groupFile.getEntityUnchecked();
                if (group.getGroupId() == null || group.getGroupId().isBlank()) {
                    state.recordError(groupFile,
                            "Group file must specify a non-empty groupId (use 'default' to configure the default group).");
                }
            }

            for (PollingDataFile file : state.fromTypeIndex(Type.ARTIFACT)) {
                Artifact artifact = file.getEntityUnchecked();

                if (!matchesRegistryId(artifact.getRegistryIds())) {
                    log.debug("Ignoring artifact {} (registryIds {} does not include {})",
                            artifact.getArtifactId(), artifact.getRegistryIds(), pollingConfig.getRegistryId());
                    continue;
                }

                if (artifact.getGroupId() == null || artifact.getGroupId().isBlank()) {
                    artifact.setGroupId(DEFAULT_GROUP_ID);
                }

                if (state.checkArtifactConflict(artifact.getGroupId(), artifact.getArtifactId(), file.getSourceId())) {
                    state.recordError(file, "Artifact '%s:%s' is defined in multiple sources: '%s' and '%s'. "
                            + "Each artifact must be defined in exactly one source.",
                            artifact.getGroupId(), artifact.getArtifactId(),
                            state.getArtifactSource(artifact.getGroupId(), artifact.getArtifactId()),
                            file.getSourceId());
                    continue;
                }

                processArtifact(state, file, artifact);
            }

            // Import declared groups that have no artifacts (not yet processed by processGroupRef)
            for (PollingDataFile groupFile : state.fromTypeIndex(Type.GROUP)) {
                if (!groupFile.isProcessed()) {
                    Group group = groupFile.getEntityUnchecked();
                    if (group.getGroupId() != null && !group.getGroupId().isBlank()
                            && matchesRegistryId(group.getRegistryIds())) {
                        processGroupRef(state, group.getGroupId());
                    }
                }
            }
        } else {
            log.debug("No registry config found for ID '{}'. requireRegistryConfig={}",
                    pollingConfig.getRegistryId(), pollingConfig.isRequireRegistryConfig());
            if (pollingConfig.isRequireRegistryConfig()) {
                state.recordError("Data source does not contain a registry configuration matching ID '%s'. "
                        + "To allow loading without a registry config, set "
                        + "apicurio.polling-storage.require-registry-config=false.",
                        pollingConfig.getRegistryId());
            } else {
                log.warn("Data source does not contain data for this registry (ID = {})",
                        pollingConfig.getRegistryId());
            }
        }
    }

    private void processConfigurationProperties(ProcessingState state) {
        var properties = state.getCurrentRegistry().getProperties();
        if (properties != null) {
            for (ConfigurationProperty property : properties) {
                try {
                    var dto = new DynamicConfigPropertyDto();
                    dto.setName(property.getName());
                    dto.setValue(property.getValue());
                    log.trace("Importing {}",dto);
                    state.getStorage().setConfigProperty(dto);
                } catch (Exception ex) {
                    state.recordError("Could not import configuration property %s: %s", property.getName(),
                            ex.getMessage());
                }
            }
        }
    }

    private void processGlobalRules(ProcessingState state) {
        var globalRules = state.getCurrentRegistry().getGlobalRules();
        if (globalRules != null) {
            for (Rule globalRule : globalRules) {
                try {
                    var e = new GlobalRuleEntity();
                    e.ruleType = RuleType.fromValue(globalRule.getRuleType());
                    e.configuration = globalRule.getConfig();
                    log.trace("Importing {}",e);
                    state.getStorage().importGlobalRule(e);
                } catch (Exception ex) {
                    state.recordError("Could not import global rule %s: %s", globalRule.getRuleType(),
                            ex.getMessage());
                }
            }
        }
    }

    private void processPeers(ProcessingState state) {
        var peers = state.getCurrentRegistry().getPeers();
        if (peers != null) {
            for (Peer peer : peers) {
                if (peer == null) {
                    state.recordError("Could not import peer: entry is null.");
                    continue;
                }
                try {
                    var dto = PeerDto.builder()
                            .peerId(peer.getPeerId())
                            .url(peer.getUrl())
                            .name(peer.getName())
                            .description(peer.getDescription())
                            .enabled(peer.getEnabled() == null || peer.getEnabled())
                            .credentialSecretRef(peer.getCredentialSecretRef())
                            .build();
                    log.trace("Importing peer {}", dto);
                    // The same outbound address policy as the admin API: a declarative peer must not
                    // be able to reach an address that an API-created peer is refused.
                    peerAddressPolicy.validateUrl(dto.getUrl());
                    state.getStorage().createPeer(dto);
                } catch (Exception ex) {
                    state.recordError("Could not import peer %s: %s", peer.getPeerId(), ex.getMessage());
                }
            }
        }
    }

    private void processArtifact(ProcessingState state, PollingDataFile artifactFile, Artifact artifact) {
        // Shared across versions: once the artifact has been imported it must not be imported again,
        // even when importing one of its versions later fails.
        AtomicBoolean artifactImported = new AtomicBoolean(false);

        var group = processGroupRef(state, artifact.getGroupId());
        if (group != null) {
            List<Version> versions = artifact.getVersions();
            if (versions == null || versions.isEmpty()) {
                importArtifactMetadata(state, artifactFile, artifact, artifactImported);
                if (artifactImported.get()) {
                    processArtifactRules(state, artifact);
                }
                artifactFile.setProcessed(true);
                return;
            }

            // Preserve the original YAML-specified type so each version independently
            // resolves its own content type. The artifact-level type is set from the
            // first successfully resolved version when the YAML doesn't specify one.
            final String yamlArtifactType = artifact.getArtifactType();

            List<String> publishedVersions = new ArrayList<>();
            for (int i = 0; i < versions.size(); i++) {
                Version version = versions.get(i);
                try {
                    importVersion(state, artifactFile, artifact, version, i, yamlArtifactType, artifactImported,
                            publishedVersions);
                } catch (Exception ex) {
                    state.recordError(artifactFile, "Could not import artifact version '%s': %s",
                            artifact.getGroupId() + ":" + artifact.getArtifactId() + ":" + version.getVersion(),
                            ex.getMessage());
                }
            }
            if (!publishedVersions.isEmpty()) {
                long time = TimestampParser.parse(artifact.getModifiedOn(), state.getCommitTime());
                state.getStorage().importBranch(BranchEntity.builder()
                        .groupId(artifact.getGroupId()).artifactId(artifact.getArtifactId())
                        .branchId(BranchId.LATEST.getRawBranchId()).systemDefined(true)
                        .owner(artifact.getOwner()).createdOn(time).modifiedOn(time)
                        .versions(publishedVersions).build());
            }
            processArtifactRules(state, artifact);
            artifactFile.setProcessed(true);
        }
        // Note: if group is null, processGroupRef() already recorded the error
    }

    private void importArtifactMetadata(ProcessingState state, PollingDataFile artifactFile,
                                       Artifact artifact, AtomicBoolean artifactImported) {
        if (artifact.getArtifactType() == null || artifact.getArtifactType().isBlank()) {
            state.recordError(artifactFile,
                    "Versionless artifact '%s:%s' must specify artifactType explicitly: artifactType is required when there are no versions.",
                    artifact.getGroupId(), artifact.getArtifactId());
            return;
        }
        String validatedType;
        try {
            validatedType = utils.determineArtifactType(null, artifact.getArtifactType());
        } catch (Exception ex) {
            state.recordError(artifactFile, "Artifact '%s' has invalid artifactType '%s': %s",
                    artifact.getArtifactId(), artifact.getArtifactType(), ex.getMessage());
            return;
        }
        ArtifactEntity artifactEntity = new ArtifactEntity();
        artifactEntity.groupId = artifact.getGroupId();
        artifactEntity.artifactId = artifact.getArtifactId();
        artifactEntity.artifactType = validatedType;
        artifactEntity.name = artifact.getName();
        artifactEntity.description = artifact.getDescription();
        artifactEntity.labels = withSourceLabel(artifact.getLabels(), artifactFile.getSourceId());
        artifactEntity.owner = artifact.getOwner();
        artifactEntity.createdOn = TimestampParser.parse(artifact.getCreatedOn(), state.getCommitTime());
        artifactEntity.modifiedOn = TimestampParser.parse(artifact.getModifiedOn(), state.getCommitTime());
        try {
            state.getStorage().importArtifact(artifactEntity);
            state.incrementArtifactCount();
            artifactImported.set(true);
        } catch (Exception ex) {
            state.recordError(artifactFile, "Could not import artifact '%s': %s",
                    artifact.getArtifactId(), ex.getMessage());
        }
    }

    private void importVersion(ProcessingState state, PollingDataFile artifactFile, Artifact artifact,
            Version version, int i, String yamlArtifactType, AtomicBoolean artifactImported,
            List<String> publishedVersions) {
        final VersionContentResult result = processVersionContent(state, artifactFile, artifact, version,
                yamlArtifactType);
        if (result == null) {
            state.recordError(artifactFile, "Could not import content for artifact version %s.",
                    artifact.getGroupId() + ":" + artifact.getArtifactId() + ":" + version.getVersion());
            return;
        }

        // When artifactType is not specified in the YAML, use the type resolved
        // from the first version's content detection. This also propagates to
        // PollingDataValidator which reads artifact.getArtifactType().
        if (artifact.getArtifactType() == null) {
            artifact.setArtifactType(result.resolvedArtifactType());
        } else if (yamlArtifactType == null
                && !artifact.getArtifactType().equals(result.resolvedArtifactType())) {
            state.recordError(artifactFile,
                    "Version %s resolves to %s, but the artifact type is %s (from version 1); "
                    + "set `artifactType` explicitly.",
                    version.getVersion(), result.resolvedArtifactType(), artifact.getArtifactType());
            return;
        }

        if (!artifactImported.get()) {
            ArtifactEntity artifactEntity = new ArtifactEntity();
            artifactEntity.groupId = artifact.getGroupId();
            artifactEntity.artifactId = artifact.getArtifactId();
            artifactEntity.artifactType = artifact.getArtifactType();
            artifactEntity.name = artifact.getName();
            artifactEntity.description = artifact.getDescription();
            artifactEntity.labels = withSourceLabel(artifact.getLabels(), artifactFile.getSourceId());
            artifactEntity.owner = artifact.getOwner();
            artifactEntity.createdOn = TimestampParser.parse(artifact.getCreatedOn(), state.getCommitTime());
            artifactEntity.modifiedOn = TimestampParser.parse(artifact.getModifiedOn(), state.getCommitTime());
            state.getStorage().importArtifact(artifactEntity);
            state.incrementArtifactCount();
            artifactImported.set(true);
        }

        var e = new ArtifactVersionEntity();
        e.groupId = artifact.getGroupId();
        e.artifactId = artifact.getArtifactId();
        e.version = version.getVersion();
        e.versionOrder = i + 1;
        if (version.getGlobalId() != null) {
            e.globalId = version.getGlobalId();
        } else if (pollingConfig.isDeterministicIdGenerationEnabled()) {
            // See DeterministicIdGenerator's Javadoc: these coordinates are what serializers'
            // embedded IDs resolve against in production. Don't change what's hashed here
            // without a versioned ID scheme and a migration path.
            e.globalId = DeterministicIdGenerator.globalId(
                    artifact.getGroupId(), artifact.getArtifactId(), version.getVersion());
        } else {
            state.recordError(artifactFile, "globalId is required for version %s (deterministic ID generation is disabled)",
                    artifact.getGroupId() + ":" + artifact.getArtifactId() + ":" + version.getVersion());
            return;
        }
        e.state = version.getState() != null
                ? VersionState.fromValue(version.getState())
                : VersionState.ENABLED;
        e.name = version.getName();
        e.description = version.getDescription();
        e.labels = version.getLabels();
        e.owner = version.getOwner();
        e.contentId = result.contentId();
        e.createdOn = TimestampParser.parse(version.getCreatedOn(), state.getCommitTime());
        e.modifiedOn = TimestampParser.parse(version.getModifiedOn(), state.getCommitTime());

        log.trace("Importing {}",e);
        state.getStorage().importArtifactVersion(e);
        if (e.state != VersionState.DRAFT) {
            publishedVersions.add(e.version);
        }
        state.incrementVersionCount();
    }

    private void processArtifactRules(ProcessingState state, Artifact artifact) {
        var rules = artifact.getRules();
        if (rules != null) {
            for (Rule rule : rules) {
                try {
                    var e = new ArtifactRuleEntity();
                    e.groupId = artifact.getGroupId();
                    e.artifactId = artifact.getArtifactId();
                    e.type = RuleType.fromValue(rule.getRuleType());
                    e.configuration = rule.getConfig();
                    log.trace("Importing {}",e);
                    state.getStorage().importArtifactRule(e);
                } catch (Exception ex) {
                    state.recordError("Could not import rule %s for artifact '%s': %s", rule.getRuleType(),
                            artifact.getGroupId() + ":" + artifact.getArtifactId(), ex.getMessage());
                }
            }
        }
    }

    private void processGroupRules(ProcessingState state, Group group, String groupId) {
        var rules = group.getRules();
        if (rules != null) {
            for (Rule rule : rules) {
                try {
                    var e = new GroupRuleEntity();
                    e.groupId = groupId;
                    e.type = RuleType.fromValue(rule.getRuleType());
                    e.configuration = rule.getConfig();
                    log.trace("Importing {}",e);
                    state.getStorage().importGroupRule(e);
                } catch (Exception ex) {
                    state.recordError("Could not import rule %s for group '%s': %s", rule.getRuleType(),
                            groupId, ex.getMessage());
                }
            }
        }
    }

    private Group processGroupRef(ProcessingState state, String groupName) {
        final boolean isDefault = groupName == null || new GroupId(groupName).isDefaultGroup();

        var groupFiles = state.fromTypeIndex(Type.GROUP).stream().filter(f -> {
            Group group = f.getEntityUnchecked();
            if (!matchesRegistryId(group.getRegistryIds()) || group.getGroupId() == null
                    || group.getGroupId().isBlank()) {
                return false;
            }
            if (isDefault) {
                return new GroupId(group.getGroupId()).isDefaultGroup();
            }
            return groupName.equals(group.getGroupId());
        }).collect(Collectors.toList());

        if (groupFiles.isEmpty()) {
            if (isDefault) {
                // The default group is implicit when no physical group metadata file is present.
                Group defaultGroup = new Group();
                defaultGroup.setGroupId(DEFAULT_GROUP_ID);
                return defaultGroup;
            }
            state.recordError("Could not find group with ID %s for registry %s", groupName,
                    pollingConfig.getRegistryId());
            return null;
        } else if (groupFiles.size() > 1) {
            groupFiles.forEach(f -> f.setProcessed(true));
            state.recordError("Multiple groups with ID %s found for registry %s: %s",
                    isDefault ? DEFAULT_GROUP_ID : groupName, pollingConfig.getRegistryId(), groupFiles);
            return null;
        } else {
            var groupFile = groupFiles.get(0);
            Group group = groupFile.getEntityUnchecked();
            if (groupFile.isProcessed()) {
                return group;
            }
            if (isDefault) {
                if (group.getOwner() != null) {
                    groupFile.setProcessed(true);
                    state.recordError(groupFile, "The default group cannot have an owner.");
                    return null;
                }
                if (group.getArtifactsType() != null) {
                    groupFile.setProcessed(true);
                    state.recordError(groupFile, "The default group cannot specify artifactsType.");
                    return null;
                }
            }
            try {
                var e = new GroupEntity();
                e.groupId = isDefault ? DEFAULT_GROUP_ID : group.getGroupId();
                e.description = group.getDescription();
                e.labels = withSourceLabel(group.getLabels(), groupFile.getSourceId());
                e.owner = isDefault ? null : group.getOwner();
                e.artifactsType = isDefault ? null : group.getArtifactsType();
                e.createdOn = TimestampParser.parse(group.getCreatedOn(), state.getCommitTime());
                e.modifiedOn = TimestampParser.parse(group.getModifiedOn(), state.getCommitTime());
                log.trace("Importing {}",e);
                state.getStorage().importGroup(e);
                processGroupRules(state, group, e.groupId);
                state.incrementGroupCount();
                groupFile.setProcessed(true);
                return group;
            } catch (Exception ex) {
                state.recordError(groupFile, "Could not import group '%s': %s", group.getGroupId(), ex.getMessage());
                return null;
            }
        }
    }

    private record VersionContentResult(long contentId, String resolvedArtifactType) {}

    /**
     * Processes content for a version. Supports two modes:
     * <ul>
     * <li>Mode A (simple): Version has only {@code content} field pointing to a raw content file.
     *     contentId is generated from a hash-based sequence.</li>
     * <li>Mode B (with metadata): Version has {@code contentMetadata} field pointing to a Content entity
     *     (a {@code content} metadata file, e.g. {@code $type: content-v1}) which specifies the content file path, optional explicit
     *     contentId, and optional references.</li>
     * </ul>
     *
     * @return the content result with contentId and resolved artifact type, or null on failure
     */
    private VersionContentResult processVersionContent(ProcessingState state, PollingDataFile artifactFile,
                                                       Artifact artifact, Version version, String artifactType) {
        String contentPath = version.getContent();
        String contentMetadataPath = version.getContentMetadata();

        if (contentPath == null || contentPath.isBlank()) {
            state.recordError(artifactFile, "Version has no content path specified");
            return null;
        }

        final Content contentMetadata = loadContentMetadata(state, artifactFile, contentMetadataPath);
        if (contentMetadataPath != null && !contentMetadataPath.isBlank() && contentMetadata == null) {
            return null;
        }

        // Load the actual content file
        var dataFile = findFileByPathRef(state, artifactFile, contentPath);
        if (dataFile == null) {
            state.recordError(artifactFile, "Could not find content file at path %s",
                    Path.of(artifactFile.getPath()).resolveSibling(contentPath).normalize());
            return null;
        }

        var data = dataFile.getData();
        if (data == null) {
            state.recordError(dataFile, "Content data is null");
            return null;
        }

        if (data.bytes().length == 0) {
            state.recordError(dataFile, "Empty content is not allowed for artifact version '%s'",
                    artifact.getGroupId() + ":" + artifact.getArtifactId() + ":" + version.getVersion());
            return null;
        }

        try {
            String contentType = detectContentType(dataFile.getPath(), ContentTypes.APPLICATION_JSON);

            // Convert YAML to JSON only for content written in genuine YAML syntax that isn't
            // already JSON-object- or XML-shaped: isParsableYaml() rejects anything starting with
            // `{` or `<`, so most .avsc/.json files (and .yaml/.yml files that happen to contain
            // a JSON object) are hashed as committed, not converted.
            //
            // COMPATIBILITY WARNING: `data` after this point is what contentId/contentHash are
            // computed from (see resolveContentId() below), not the source file's own bytes.
            // yamlToJson()'s byte-for-byte output is not a stable hashing contract -- it depends
            // on the Jackson/SnakeYAML versions in use, and a dependency bump that changes its
            // formatting silently changes contentId for everyone already relying on it. See
            // "Deterministic ID stability" in docs/dev/compatibility.md before touching this, or
            // before bumping either library.
            if (!ContentTypes.APPLICATION_YAML.equals(contentType)
                    && ContentTypeUtil.isParsableYaml(data)) {
                data = ContentTypeUtil.yamlToJson(data);
            }
            var typedContent = TypedContent.create(data, contentType);

            // When no explicit artifact type is given, use the file extension as a hint
            // for unambiguous types (.avsc→AVRO, .proto→PROTOBUF, etc.).
            // Ambiguous extensions (.json, .yaml, .yml) fall through to content-based detection.
            final String artifactTypeHint = artifactType != null
                    ? artifactType : detectArtifactTypeFromExtension(dataFile.getPath());
            final String resolvedArtifactType = utils.determineArtifactType(typedContent, artifactTypeHint);

            // Build reference list from content metadata for hashing and storage
            final List<ArtifactReferenceDto> refs = buildReferenceList(contentMetadata);

            // Calculate content hash for deduplication (include references, as SQL does)
            String contentHash = utils.getContentHash(typedContent, refs);

            // Check if this content was already imported (deduplication)
            Long existingContentId = state.getContentHashToId().get(contentHash);
            if (existingContentId != null) {
                dataFile.setProcessed(true);
                return new VersionContentResult(existingContentId, resolvedArtifactType);
            }

            final Long contentId = resolveContentId(state, dataFile, contentMetadata, data);
            if (contentId == null) {
                return null;
            }

            var e = new ContentEntity();
            e.contentId = contentId;
            e.contentHash = contentHash;
            e.contentBytes = data.bytes();
            e.canonicalHash = utils.getCanonicalContentHash(typedContent, resolvedArtifactType, null, null);
            e.artifactType = resolvedArtifactType;
            e.contentType = contentType;
            e.serializedReferences = refs.isEmpty() ? null : RegistryContentUtils.serializeReferences(refs);

            log.trace("Importing content from {}",dataFile.getPath());
            state.getStorage().importContent(e);
            state.getContentHashToId().put(contentHash, contentId);
            dataFile.setProcessed(true);
            return new VersionContentResult(contentId, resolvedArtifactType);
        } catch (InvalidArtifactTypeException ex) {
            recordArtifactTypeError(state, dataFile, artifactType, ex);
            return null;
        } catch (Exception ex) {
            state.recordError(dataFile, "Could not import content: %s", ex.getMessage());
            return null;
        }
    }

    private void recordArtifactTypeError(ProcessingState state, PollingDataFile dataFile,
                                          String artifactType, InvalidArtifactTypeException ex) {
        if (artifactType != null) {
            state.recordError(dataFile, "Could not import content: %s", ex.getMessage());
        } else {
            final var supported = ArtifactTypeUtil.getAllSupportedFileExtensions(artifactTypeProviderFactory);
            state.recordError(dataFile,
                    "Cannot determine the artifact type of `%s`: set `artifactType`, or use one of %s.",
                    Path.of(dataFile.getPath()).getFileName(), supported);
        }
    }

    /**
     * Resolves the {@code contentId} to store: an explicit one from the metadata file if given,
     * otherwise a generated one. {@code data} here is already the post-{@code yamlToJson()}
     * bytes for content written in genuine YAML syntax that isn't already JSON-object- or
     * XML-shaped (see the call site in {@link #processVersionContent}); most schema files (JSON
     * objects) are unaffected and reach this method as committed. Either way, changing what
     * reaches this method changes the generated contentId. See DeterministicIdGenerator's
     * Javadoc and "Deterministic ID stability" in docs/dev/compatibility.md.
     */
    private Long resolveContentId(ProcessingState state, PollingDataFile dataFile,
                                  Content contentMetadata, ContentHandle data) {
        if (contentMetadata != null && contentMetadata.getContentId() != null) {
            return contentMetadata.getContentId();
        } else if (pollingConfig.isDeterministicIdGenerationEnabled()) {
            return DeterministicIdGenerator.contentId(data);
        } else {
            state.recordError(dataFile, "contentId is required (deterministic ID generation is disabled)");
            return null;
        }
    }

    private List<ArtifactReferenceDto> buildReferenceList(Content contentMetadata) {
        if (contentMetadata == null || contentMetadata.getReferences() == null
                || contentMetadata.getReferences().isEmpty()) {
            return List.of();
        }
        return contentMetadata.getReferences().stream()
                .map(ref -> ArtifactReferenceDto.builder()
                        .groupId(ref.getGroupId())
                        .artifactId(ref.getArtifactId())
                        .version(ref.getVersion())
                        .name(ref.getName())
                        .build())
                .collect(Collectors.toList());
    }

    private Content loadContentMetadata(ProcessingState state, PollingDataFile artifactFile,
                                        String contentMetadataPath) {
        if (contentMetadataPath == null || contentMetadataPath.isBlank()) {
            return null;
        }
        final var metadataFile = findFileByPathRef(state, artifactFile, contentMetadataPath);
        if (metadataFile == null) {
            state.recordError(artifactFile, "Could not find content metadata file at path %s",
                    Path.of(artifactFile.getPath()).resolveSibling(contentMetadataPath).normalize());
            return null;
        }
        if (!metadataFile.isType(Type.CONTENT)) {
            state.recordError(metadataFile, "Not a valid content metadata definition (expected $type: %s)",
                    Type.CONTENT.getType());
            return null;
        }
        metadataFile.setProcessed(true);
        return metadataFile.getEntityUnchecked();
    }

    private PollingDataFile findFileByPathRef(ProcessingState state, PollingDataFile base, String ref) {
        String resolved = Path.of(base.getPath()).resolveSibling(ref).normalize().toString();
        return state.getPathIndex().get(base.getSourceId() + ":" + resolved);
    }

    /**
     * Detects content type based on file extension.
     *
     * @param path        the file path
     * @param defaultType the default content type if no extension matches, or null
     * @return the detected content type, or defaultType if no match
     */
    protected static String detectContentType(String path, String defaultType) {
        final String lowerPath = path.toLowerCase(Locale.ROOT);
        if (lowerPath.endsWith(".yaml") || lowerPath.endsWith(".yml")) {
            return ContentTypes.APPLICATION_YAML;
        } else if (lowerPath.endsWith(".xml") || lowerPath.endsWith(".wsdl")
                || lowerPath.endsWith(".xsd")) {
            return ContentTypes.APPLICATION_XML;
        } else if (lowerPath.endsWith(".proto")) {
            return ContentTypes.APPLICATION_PROTOBUF;
        } else if (lowerPath.endsWith(".graphql") || lowerPath.endsWith(".gql")) {
            return ContentTypes.APPLICATION_GRAPHQL;
        } else if (lowerPath.endsWith(".thrift")) {
            return ContentTypes.APPLICATION_THRIFT;
        }
        return defaultType;
    }

    protected String detectArtifactTypeFromExtension(String path) {
        return ArtifactTypeUtil.detectArtifactTypeFromExtension(path, artifactTypeProviderFactory);
    }

    /**
     * Adds the source label to a labels map if the source-label-key is configured.
     * Returns the original map (or a new one) with the label added.
     */
    private Map<String, String> withSourceLabel(Map<String, String> labels, String sourceId) {
        String key = pollingConfig.getSourceLabelKey();
        if (key == null || key.isEmpty()) {
            return labels;
        }
        var result = labels != null ? new LinkedHashMap<>(labels) : new LinkedHashMap<String, String>();
        result.put(key, sourceId);
        return result;
    }
}
