package io.apicurio.registry.limits;

import io.apicurio.registry.storage.decorator.RegistryStorageDecorator;
import io.apicurio.registry.storage.decorator.RegistryStorageDecoratorBase;
import io.apicurio.registry.storage.decorator.RegistryStorageDecoratorOrderConstants;
import io.apicurio.registry.storage.dto.ArtifactMetaDataDto;
import io.apicurio.registry.storage.dto.ArtifactVersionMetaDataDto;
import io.apicurio.registry.storage.dto.ContentWrapperDto;
import io.apicurio.registry.storage.dto.EditableArtifactMetaDataDto;
import io.apicurio.registry.storage.dto.EditableVersionMetaDataDto;
import io.apicurio.registry.storage.error.ArtifactNotFoundException;
import io.apicurio.registry.storage.error.RegistryStorageException;
import io.apicurio.registry.storage.error.VersionNotFoundException;
import io.apicurio.registry.storage.impl.sql.HandleFactory;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.apache.commons.lang3.tuple.Pair;
import org.eclipse.microprofile.context.ThreadContext;

import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/**
 * Decorator of {@link RegistryStorage} that applies limits enforcement, with this is possible to limit how
 * many artifacts can be created in registry... All of that is abstracted with the LimitsService and the
 * LimitsConfigurationService
 */
@ApplicationScoped
// TODO Importing is not covered under limits!
public class RegistryStorageLimitsEnforcer extends RegistryStorageDecoratorBase
        implements RegistryStorageDecorator {

    @Inject
    ThreadContext threadContext;

    @Inject
    RegistryLimitsService limitsService;

    @Inject
    RegistryLimitsConfigurationProducer limitsConfiguration;

    /**
     * The counters are updated once the write commits, so a write rolled back with its unit of work does
     * not change them.
     */
    @Inject
    HandleFactory handles;

    /**
     * @see io.apicurio.registry.storage.decorator.RegistryStorageDecorator#isEnabled()
     */
    @Override
    public boolean isEnabled() {
        return limitsConfiguration.isConfigured();
    }

    /**
     * @see io.apicurio.registry.storage.decorator.RegistryStorageDecorator#order()
     */
    @Override
    public int order() {
        return RegistryStorageDecoratorOrderConstants.LIMITS_ENFORCER_DECORATOR;
    }

    public Pair<ArtifactMetaDataDto, ArtifactVersionMetaDataDto> createArtifact(String groupId,
            String artifactId, String artifactType, EditableArtifactMetaDataDto artifactMetaData,
            String version, ContentWrapperDto versionContent, EditableVersionMetaDataDto versionMetaData,
            List<String> versionBranches, boolean versionIsDraft, boolean dryRun, String owner)
            throws RegistryStorageException {
        Pair<ArtifactMetaDataDto, ArtifactVersionMetaDataDto> rval = withLimitsCheck(
                () -> limitsService.canCreateArtifact(artifactMetaData, versionContent, versionMetaData))
                .execute(() -> delegate.createArtifact(groupId, artifactId, artifactType, artifactMetaData,
                        version, versionContent, versionMetaData, versionBranches, versionIsDraft, dryRun,
                        owner));
        if (!dryRun) {
            handles.afterCommit(limitsService::artifactCreated);
        }
        return rval;
    }

    public ArtifactVersionMetaDataDto createArtifactVersion(String groupId, String artifactId, String version,
            String artifactType, ContentWrapperDto content, EditableVersionMetaDataDto metaData,
            List<String> branches, boolean isDraft, boolean dryRun, String owner)
            throws RegistryStorageException {
        ArtifactVersionMetaDataDto dto = withLimitsCheck(
                () -> limitsService.canCreateArtifactVersion(groupId, artifactId, metaData, content.getContent()))
                .execute(() -> delegate.createArtifactVersion(groupId, artifactId, version, artifactType,
                        content, metaData, branches, isDraft, dryRun, owner));
        if (!dryRun) {
            handles.afterCommit(() -> limitsService.artifactVersionCreated(groupId, artifactId));
        }
        return dto;
    }

    public ArtifactVersionMetaDataDto createArtifactVersionIfLatest(String groupId, String artifactId,
            String version, String artifactType, ContentWrapperDto content, EditableVersionMetaDataDto metaData,
            List<String> branches, boolean isDraft, String owner, int expectedBaseVersionOrder,
            EditableArtifactMetaDataDto artifactMetaData) {
        ArtifactVersionMetaDataDto result = withLimitsCheck(
                () -> limitsService.canCreateArtifactVersion(groupId, artifactId, metaData, content.getContent()))
                .execute(() -> delegate.createArtifactVersionIfLatest(groupId, artifactId, version, artifactType,
                        content, metaData, branches, isDraft, owner, expectedBaseVersionOrder, artifactMetaData));
        handles.afterCommit(() -> limitsService.artifactVersionCreated(groupId, artifactId));
        return result;
    }

    /**
     * @see io.apicurio.registry.storage.decorator.RegistryStorageDecorator#updateArtifactMetaData(java.lang.String,
     *      java.lang.String, io.apicurio.registry.storage.dto.EditableArtifactMetaDataDto)
     */
    public void updateArtifactMetaData(String groupId, String artifactId,
            EditableArtifactMetaDataDto metaData) throws ArtifactNotFoundException, RegistryStorageException {
        withLimitsCheck(() -> limitsService.checkMetaData(metaData)).execute(() -> {
            delegate.updateArtifactMetaData(groupId, artifactId, metaData);
            return null;
        });
    }

    /**
     * @see io.apicurio.registry.storage.decorator.RegistryStorageDecoratorBase#updateArtifactVersionMetaData(java.lang.String,
     *      java.lang.String, java.lang.String, io.apicurio.registry.storage.dto.EditableVersionMetaDataDto)
     */
    public void updateArtifactVersionMetaData(String groupId, String artifactId, String version,
            EditableVersionMetaDataDto metaData)
            throws ArtifactNotFoundException, VersionNotFoundException, RegistryStorageException {

        withLimitsCheck(() -> limitsService.checkMetaData(metaData)).execute(() -> {
            delegate.updateArtifactVersionMetaData(groupId, artifactId, version, metaData);
            return null;
        });
    }

    /**
     * @see io.apicurio.registry.storage.decorator.RegistryStorageDecorator#deleteArtifact(java.lang.String,
     *      java.lang.String)
     */
    public List<String> deleteArtifact(String groupId, String artifactId)
            throws ArtifactNotFoundException, RegistryStorageException {
        List<String> ids = delegate.deleteArtifact(groupId, artifactId);
        handles.afterCommit(limitsService::artifactDeleted);
        return ids;
    }

    /**
     * @see io.apicurio.registry.storage.decorator.RegistryStorageDecorator#deleteArtifacts(java.lang.String)
     */
    public void deleteArtifacts(String groupId) throws RegistryStorageException {
        delegate.deleteArtifacts(groupId);
        handles.afterCommit(limitsService::artifactDeleted);
    }

    /**
     * @see io.apicurio.registry.storage.decorator.RegistryStorageDecorator#deleteArtifactVersion(java.lang.String,
     *      java.lang.String, java.lang.String)
     */
    public void deleteArtifactVersion(String groupId, String artifactId, String version)
            throws ArtifactNotFoundException, VersionNotFoundException, RegistryStorageException {
        delegate.deleteArtifactVersion(groupId, artifactId, version);
        handles.afterCommit(() -> limitsService.artifactVersionDeleted(groupId, artifactId));
    }

    /**
     * Notice the "threadContext.withContextCapture" because of using CompletionStage it's possible that
     * certain operations may be executed in different threads. We need context propagation to move the
     * ThreadLocale context from one thread to another, that's why we use withContextCapture
     *
     * @param checker
     * @return
     */
    public LimitedActionExecutor withLimitsCheck(LimitsChecker checker) {
        return new LimitedActionExecutor() {
            @SuppressWarnings({ "unchecked", "rawtypes" })
            public <T> T execute(LimitedAction<T> action) {
                LimitsCheckResult r = checker.get();
                if (r.isAllowed()) {
                    T result = action.get();
                    if (result instanceof CompletionStage) {
                        result = (T) threadContext.withContextCapture((CompletionStage) result);
                    }
                    return result;
                } else {
                    throw new LimitExceededException(r.getMessage());
                }
            }
        };
    }

    @FunctionalInterface
    private interface LimitsChecker extends Supplier<LimitsCheckResult> {
    }

    @FunctionalInterface
    private interface LimitedAction<T> extends Supplier<T> {
    }

    @FunctionalInterface
    private interface LimitedActionExecutor {

        <T> T execute(LimitedAction<T> action);
    }
}
