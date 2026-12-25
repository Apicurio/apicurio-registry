package io.apicurio.registry.storage.impl.polling;

import io.apicurio.common.apps.config.DynamicConfigPropertyDto;
import io.apicurio.common.apps.config.DynamicConfigStorage;
import io.apicurio.registry.content.TypedContent;
import io.apicurio.registry.model.BranchId;
import io.apicurio.registry.model.GA;
import io.apicurio.registry.model.GAV;
import io.apicurio.registry.storage.RegistryStorage;
import io.apicurio.registry.storage.dto.*;
import io.apicurio.registry.storage.error.RegistryStorageException;
import io.apicurio.registry.storage.error.VersionNotFoundException;
import io.apicurio.registry.storage.impl.polling.sql.AbstractReadOnlyRegistryStorage;
import io.apicurio.registry.storage.impl.polling.sql.BlueSqlStorage;
import io.apicurio.registry.storage.impl.polling.sql.GreenSqlStorage;
import io.apicurio.registry.types.RuleType;
import io.apicurio.registry.types.VersionState;
import io.apicurio.registry.utils.impexp.Entity;
import jakarta.inject.Inject;
import org.slf4j.Logger;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Consumer;
import java.util.function.Function;


/**
 * Abstract base class for polling-based registry storage implementations.
 * Provides the blue-green switching pattern for loading data from external sources
 * (Git, Kubernetes ConfigMaps, etc.) without service interruption.
 */
public abstract class AbstractPollingRegistryStorage<MARKER extends SourceMarker> extends AbstractReadOnlyRegistryStorage {

    @Inject
    Logger log;

    @Inject
    BlueSqlStorage blue;

    @Inject
    GreenSqlStorage green;

    // Fair lock, so we ensure the writer does not wait indefinitely under high throughput.
    private final ReentrantReadWriteLock switchLock = new ReentrantReadWriteLock(true);

    private RegistryStorage active = null;
    private RegistryStorage inactive = null;

    private volatile State state = State.READY_TO_WRITE;

    private enum State {
        READY_TO_SWITCH, // Data has been loaded to the inactive storage, but not yet published
        READY_TO_WRITE, // Latest data has been published, and we are ready to write to the inactive storage
    }

    // The poll result pending switch (holds the commit action)
    private PollingResult<MARKER> pendingResult = null;

    // Tracks consecutive switch failures for deadlock prevention
    private int switchRetryCount = 0;
    private static final int MAX_SWITCH_RETRIES = 3;

    // The processing result pending switch (holds load stats)
    private PollingProcessingResult pendingProcessingResult = null;

    // Tracks whether the first successful data load has completed.
    // Used by isReady() to prevent serving empty results before initial data is available.
    private volatile boolean isReady = false;

    // Set after every poll that completes without throwing, regardless of whether it found
    // changes or whether a load/switch followed. Deliberately distinct from
    // status.getLastSuccessfulSync(), which only advances on a successful blue-green switch
    // (i.e., when there were changes to load) -- using that for staleness would flip a healthy,
    // idle source (no new commits for a while, which is normal) to not-ready. See isStale().
    private volatile Instant lastSuccessfulPoll = null;

    // Whether isStale() already logged the current stale period, so it logs once per period
    // (on the transition into staleness) rather than once per isReady() call.
    private volatile boolean staleLogged = false;

    // When set, the next refresh cycle will poll immediately without waiting
    // for the poll period. Used by requestSync() and K8s watch callbacks.
    private volatile boolean syncRequested = false;

    private volatile boolean initialized = false;
    private PollingStorageConfig pollingConfig;
    private PollingDataSourceManager<MARKER> pollingDataSourceManager;
    private Debouncer<PollingResult<MARKER>> debouncer;

    private final ReentrantLock refreshLock = new ReentrantLock();

    private Instant lastRefresh = Instant.MIN;

    private volatile PollingStorageStatus status = PollingStorageStatus.initializing();

    // Tracks whether the current ERROR state includes a poll() failure.
    // Only poll-level errors (transient) should self-clear on the next successful poll.
    // Load-level errors (bad data) must persist until valid data is loaded.
    private boolean pollFailed = false;

    // Persists load-level errors across poll failure/recovery cycles.
    // Cleared only when loadInactive() succeeds, so a transient poll failure
    // cannot erase the evidence of a rejected commit.
    private List<PollingError> loadErrors = List.of();

    @Override
    public String storageName() {
        return pollingConfig.getStorageName();
    }

    protected void initialize(PollingStorageConfig pollingConfig, PollingDataSourceManager<MARKER> pollingDataSourceManager) {
        this.pollingConfig = pollingConfig;
        this.pollingDataSourceManager = pollingDataSourceManager;
        this.debouncer = new Debouncer<>(pollingConfig.getDebounceQuietPeriod(), pollingConfig.getDebounceMaxWaitPeriod());

        log.info("Using {} storage", storageName());

        green.initialize();
        blue.initialize();

        try {
            active = green;
            inactive = blue;
            pollingDataSourceManager.start();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        initialized = true;
    }

    /**
     * Periodically called to check for changes and update storage.
     * <p>
     * It is expected that this method will be called often,
     * and has its own logic for timing actual storage refreshes.
     * <p>
     * This method is thread-safe.
     */
    protected void tryRefresh() {
        if (!initialized) {
            return;
        }
        if (refreshLock.tryLock()) {
            try {
                log.trace("Running {} refresh. Active database is {} and state is {}.",
                        storageName(), active == green ? "green" : "blue", state);

                switch (state) {
                    case READY_TO_SWITCH -> handleReadyToSwitch();
                    case READY_TO_WRITE -> handleReadyToWrite();
                }
                log.trace("{} refresh finished. Active database is {} and state is {}.",
                        storageName(), active == green ? "green" : "blue", state);
            } finally {
                refreshLock.unlock();
            }
        }
    }

    private void handleReadyToSwitch() {
        MARKER completedMarker = pendingResult.getMarker();
        if (doSwitch()) {
            switchRetryCount = 0;
            pendingResult.commit();
            pendingResult = null;
            var completedResult = pendingProcessingResult;
            pendingProcessingResult = null;
            status = PollingStorageStatus.builder()
                    .syncState(PollingStorageStatus.SyncState.IDLE)
                    .sources(completedMarker.toSources())
                    .lastSuccessfulSync(Instant.now())
                    .lastSyncAttempt(status.getLastSyncAttempt())
                    .groupCount(completedResult.getGroupCount())
                    .artifactCount(completedResult.getArtifactCount())
                    .versionCount(completedResult.getVersionCount())
                    .errors(Collections.emptyList())
                    .warnings(completedResult.getWarnings())
                    .build();
            if (!isReady) {
                isReady = true;
                log.info("{} initial data load completed, storage is now ready", storageName());
            }
        } else {
            onSwitchFailed();
        }
    }

    private void onSwitchFailed() {
        switchRetryCount++;
        if (switchRetryCount >= MAX_SWITCH_RETRIES) {
            log.error("{} failed to acquire write lock after {} attempts, " +
                    "discarding pending update to prevent deadlock", storageName(), MAX_SWITCH_RETRIES);
            status = status.toBuilder()
                    .syncState(PollingStorageStatus.SyncState.ERROR)
                    .errors(List.of(new PollingError("Failed to publish update: could not acquire write lock after "
                            + MAX_SWITCH_RETRIES + " attempts")))
                    .build();
            pendingResult = null;
            pendingProcessingResult = null;
            state = State.READY_TO_WRITE;
            switchRetryCount = 0;
        } else {
            status = status.toBuilder()
                    .syncState(PollingStorageStatus.SyncState.SWITCHING)
                    .build();
        }
    }

    private void handleReadyToWrite() {
        var now = Instant.now();
        boolean forceRefresh = syncRequested;
        if (forceRefresh) {
            syncRequested = false;
        }
        if (forceRefresh || now.isAfter(lastRefresh.plus(pollingConfig.getPollPeriod()))) {
            lastRefresh = now;
            status = status.toBuilder()
                    .lastSyncAttempt(now)
                    .build();
            log.debug("Running {} poll. Active database is {} and state is {}.",
                    storageName(), active == green ? "green" : "blue", state);
            pollAndLoad();
        }
    }

    private void pollAndLoad() {
        try {
            var pollResult = pollingDataSourceManager.poll();
            // A poll that returns at all (doesn't throw) means the sync source was reachable
            // and readable just now, whether or not it had any changes. isStale() uses this,
            // not lastSuccessfulSync, so an idle-but-healthy source (no new commits, which is
            // normal) doesn't flip to not-ready just because nothing changed recently -- only a
            // source that stops being pollable at all does. See isStale() for why this matters.
            lastSuccessfulPoll = Instant.now();
            if (pollFailed) {
                pollFailed = false;
                if (!loadErrors.isEmpty()) {
                    status = status.toBuilder()
                            .syncState(PollingStorageStatus.SyncState.ERROR)
                            .errors(loadErrors)
                            .build();
                } else {
                    status = status.toBuilder()
                            .syncState(PollingStorageStatus.SyncState.IDLE)
                            .errors(Collections.emptyList())
                            .build();
                }
            }
            if (pollResult.isHasChanges()) {
                debouncer.onChange(pollResult, pollResult.getMarker().toSources());
            }
            if (debouncer.isReady()) {
                loadInactive(debouncer.pending());
                debouncer.reset();
            }
        } catch (Exception e) {
            log.error("{} poll/load failed: {}", storageName(), e.getMessage(), e);
            pollFailed = true;
            final var pollError = new PollingError(
                    "Poll failed: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
            final var allErrors = new ArrayList<>(loadErrors);
            allErrors.add(pollError);
            status = status.toBuilder()
                    .syncState(PollingStorageStatus.SyncState.ERROR)
                    .errors(allErrors)
                    .build();
        }
    }

    /**
     * Loads data from a poll result into the inactive database and prepares for a switch.
     */
    private void loadInactive(PollingResult<MARKER> pollResult) {
        try {
            status = status.toBuilder()
                    .syncState(PollingStorageStatus.SyncState.LOADING)
                    .build();

            inactive.deleteAllUserData();
            var result = pollingDataSourceManager.process(inactive, pollResult);
            if (result.isSuccessful()) {
                log.info("{} update loaded successfully (marker: {})", storageName(), pollResult.getMarker());
                loadErrors = List.of();
                pendingResult = pollResult;
                pendingProcessingResult = result;
                state = State.READY_TO_SWITCH;
            } else {
                log.error("{} update failed to load (marker: {}). {} error(s):",
                        storageName(), pollResult.getMarker(), result.getErrors().size());
                result.getErrors().forEach(e -> log.error("  - {}", e));
                // Data errors won't be fixed by retrying the same commit — commit the marker
                // so we stop re-detecting this change. A new commit will trigger a fresh attempt.
                pollResult.commit();
                loadErrors = result.getErrors();
                status = status.toBuilder()
                        .syncState(PollingStorageStatus.SyncState.ERROR)
                        .errors(loadErrors)
                        .warnings(result.getWarnings())
                        .build();
            }
        } catch (Exception e) {
            // Transient errors (H2 issues, OOM, etc.) — don't commit the marker,
            // so the next poll cycle will retry the same commit.
            log.error("{} failed to load data into inactive storage: {}", storageName(), e.getMessage(), e);
            loadErrors = List.of(new PollingError(
                    "Transient error: " +
                            (e.getMessage() != null
                                    ? e.getMessage()
                                    : e.getClass().getSimpleName())
            ));
            status = status.toBuilder()
                    .syncState(PollingStorageStatus.SyncState.ERROR)
                    .errors(loadErrors)
                    .build();
        }
    }

    /**
     * Atomically swaps the active and inactive databases.
     *
     * @return true if the switch was successful, false if the write lock could not be acquired
     */
    private boolean doSwitch() {
        try {
            if (switchLock.writeLock().tryLock(5, TimeUnit.SECONDS)) {
                try {
                    var previous = active;
                    active = inactive;
                    inactive = previous;
                } finally {
                    state = State.READY_TO_WRITE;
                    switchLock.writeLock().unlock();
                    log.info("{} update published", storageName());
                }
                return true;
            } else {
                log.warn("{} could not acquire write lock for switch within 5 seconds, will retry", storageName());
                return false;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        }
    }

    public <T> T proxy(Function<RegistryStorage, T> operation) {
        try {
            if (switchLock.readLock().tryLock(5, TimeUnit.SECONDS)) {
                try {
                    return operation.apply(active);
                } finally {
                    switchLock.readLock().unlock();
                }
            } else {
                throw new RegistryStorageException(
                        "Could not acquire read lock to get the active storage within 5 seconds");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new RegistryStorageException("Could not acquire read lock to get the active storage", ex);
        }
    }

    public void proxyAction(Consumer<RegistryStorage> action) {
        try {
            if (switchLock.readLock().tryLock(5, TimeUnit.SECONDS)) {
                try {
                    action.accept(active);
                } finally {
                    switchLock.readLock().unlock();
                }
            } else {
                throw new RegistryStorageException(
                        "Could not acquire read lock to get the active storage within 5 seconds");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new RegistryStorageException("Could not acquire read lock to get the active storage", ex);
        }
    }

    /**
     * Returns the current synchronization status of this storage.
     */
    public PollingStorageStatus getStatus() {
        return status;
    }

    /**
     * Requests an immediate synchronization.
     * The next scheduler invocation will poll without waiting for the poll period.
     */
    public void requestSync() {
        syncRequested = true;
    }

    /**
     * Performs a dry-run validation by loading data from a poll result into the inactive storage without
     * triggering a blue-green swap. Returns the processing result with success/failure and counts.
     *
     * <p>Acquires the refresh lock to prevent concurrent access with normal sync operations.
     * If a normal sync is pending (READY_TO_SWITCH) or the lock can't be acquired, throws
     * immediately so the caller can retry later.
     */
    public PollingProcessingResult dryRunValidate(PollingResult<MARKER> pollResult) {
        if (state != State.READY_TO_WRITE) {
            throw new io.apicurio.registry.storage.error.StorageBusyException(
                    "Cannot run dry-run validation while a normal sync is pending.");
        }

        if (!refreshLock.tryLock()) {
            throw new io.apicurio.registry.storage.error.StorageBusyException(
                    "Cannot run dry-run validation while a normal sync is in progress.");
        }
        try {
            // Re-check after acquiring the lock
            if (state != State.READY_TO_WRITE) {
                throw new io.apicurio.registry.storage.error.StorageBusyException(
                        "Cannot run dry-run validation while a normal sync is pending.");
            }
            inactive.deleteAllUserData();
            return pollingDataSourceManager.process(inactive, pollResult);
        } catch (RegistryStorageException e) {
            throw e;
        } catch (Exception e) {
            log.error("Dry-run validation failed: {}", e.getMessage(), e);
            throw new RegistryStorageException("Dry-run validation failed: " + e.getMessage(), e);
        } finally {
            refreshLock.unlock();
        }
    }

    @Override
    public boolean isReady() {
        return isReady && (!pollingConfig.isStaleReadinessEnabled() || !isStale());
    }

    /**
     * Whether this storage has gone too long without a successful poll to still be
     * considered ready, per {@link PollingStorageConfig#getStaleAfter()}.
     * <p>
     * Before this check existed, {@code isReady()} latched {@code true} forever after the
     * first successful load: a sync source that stopped working afterward (a load that keeps
     * failing, or -- less obviously -- a sidecar container that died and stopped producing
     * any changes to poll at all) left the registry reporting healthy while silently serving
     * increasingly stale data, with nothing but {@code /admin/gitops/status} and the logs (which
     * no standard Kubernetes probe reads) showing it.
     * <p>
     * This is based on {@code lastSuccessfulPoll} (every poll that completes without throwing),
     * not on {@code status.getLastSuccessfulSync()} (only successful blue-green switches, i.e.
     * loads with actual changes to apply) -- otherwise a healthy source that simply has nothing
     * new to report for a while, which is normal and not a problem, would be indistinguishable
     * from one that has stopped working, and would incorrectly flip to not-ready.
     * <p>
     * KNOWN LIMITATION: for a multi-repository GitOps setup, {@code GitManager.poll()} aggregates
     * per-repo change detection into one combined result, and a per-repo read failure (e.g. one
     * sidecar died) is currently swallowed as "no change" rather than surfaced as a poll failure
     * -- see {@code GitRepo#checkForChanges()}. As long as at least one *other* configured repo
     * keeps changing more often than {@code stale-after}, a dead repo in the same deployment can
     * go undetected here indefinitely. Tracked in
     * <a href="https://github.com/Apicurio/apicurio-registry/issues/11658">#11658</a>: per-repository
     * freshness, not a single combined timestamp.
     */
    private boolean isStale() {
        var lastPoll = lastSuccessfulPoll;
        if (lastPoll == null) {
            // Never polled successfully yet; isReady already covers that case (still false),
            // nothing to add.
            return false;
        }
        var stale = Instant.now().isAfter(lastPoll.plus(pollingConfig.getStaleAfter()));
        if (stale) {
            // Logged once per stale period, not on every isReady() call (a readiness probe hits
            // this often), so operators see why a pod stopped being ready without the log
            // filling up while it stays that way.
            if (!staleLogged) {
                staleLogged = true;
                if (log.isWarnEnabled()) {
                    log.warn(
                            "{} has not polled its sync source successfully in over {} (since {}); "
                                    + "reporting not ready until it recovers",
                            storageName(), pollingConfig.getStaleAfter(), lastPoll);
                }
            }
        } else {
            staleLogged = false;
        }
        return stale;
    }

    /**
     * Always {@code true}: a stale sync source means this storage's data may be out of date,
     * not that the registry process itself is broken. Reflecting staleness in {@link #isReady()}
     * (a Kubernetes readiness check, which only stops routing traffic here) rather than here (a
     * liveness check, which restarts the pod) avoids restart loops that wouldn't fix an external
     * problem like a dead sidecar or an unreachable Git remote.
     */
    @Override
    public boolean isAlive() {
        return true;
    }

    @Override
    public ContentWrapperDto getContentById(long contentId) {
        return proxy(storage -> storage.getContentById(contentId));
    }

    @Override
    public ContentWrapperDto getContentAndArtifactTypeById(long contentId) {
        return proxy(storage -> storage.getContentAndArtifactTypeById(contentId));
    }

    @Override
    public ContentWrapperDto getContentByHash(String contentHash) {
        return proxy(storage -> storage.getContentByHash(contentHash));
    }

    @Override
    public List<ArtifactVersionMetaDataDto> getArtifactVersionsByContentId(long contentId) {
        return proxy(storage -> storage.getArtifactVersionsByContentId(contentId));
    }

    @Override
    public List<Long> getEnabledArtifactContentIds(String groupId, String artifactId) {
        return proxy(storage -> storage.getEnabledArtifactContentIds(groupId, artifactId));
    }

    @Override
    public Set<String> getArtifactIds(Integer limit) {
        return proxy(storage -> storage.getArtifactIds(limit));
    }

    @Override
    public ArtifactSearchResultsDto searchArtifacts(Set<SearchFilter> filters, OrderBy orderBy,
                                                    OrderDirection orderDirection, int offset, int limit,
                                                    boolean skipCount) {
        return proxy(
                storage -> storage.searchArtifacts(filters, orderBy, orderDirection, offset, limit, skipCount));
    }

    @Override
    public VersionSearchResultsDto searchVersions(Set<SearchFilter> filters, OrderBy orderBy,
                                                  OrderDirection orderDirection, int offset, int limit,
                                                  boolean skipCount) throws RegistryStorageException {
        return proxy(
                storage -> storage.searchVersions(filters, orderBy, orderDirection, offset, limit, skipCount));
    }

    @Override
    public ArtifactMetaDataDto getArtifactMetaData(String groupId, String artifactId) {
        return proxy(storage -> storage.getArtifactMetaData(groupId, artifactId));
    }

    @Override
    public ArtifactVersionMetaDataDto getArtifactVersionMetaDataByContent(String groupId, String artifactId,
                                                                          boolean canonical, TypedContent content, List<ArtifactReferenceDto> artifactReferences) {
        return proxy(storage -> storage.getArtifactVersionMetaDataByContent(groupId, artifactId, canonical,
                content, artifactReferences));
    }

    @Override
    public List<RuleType> getArtifactRules(String groupId, String artifactId) {
        return proxy(storage -> storage.getArtifactRules(groupId, artifactId));
    }

    @Override
    public List<RuleType> getGroupRules(String groupId) throws RegistryStorageException {
        return proxy(storage -> storage.getGroupRules(groupId));
    }

    @Override
    public RuleConfigurationDto getArtifactRule(String groupId, String artifactId, RuleType rule) {
        return proxy(storage -> storage.getArtifactRule(groupId, artifactId, rule));
    }

    @Override
    public RuleConfigurationDto getGroupRule(String groupId, RuleType rule) throws RegistryStorageException {
        return proxy(storage -> storage.getGroupRule(groupId, rule));
    }

    @Override
    public ContractRuleSetDto getArtifactContractRuleset(String groupId, String artifactId) {
        return proxy(storage -> storage.getArtifactContractRuleset(groupId, artifactId));
    }

    @Override
    public ContractRuleSetDto getVersionContractRuleset(String groupId, String artifactId,
            String version) {
        return proxy(storage -> storage.getVersionContractRuleset(groupId, artifactId, version));
    }

    @Override
    public List<ContractRuleWithCoordinatesDto> getContractRulesByTag(String tag) {
        return proxy(storage -> storage.getContractRulesByTag(tag));
    }

    @Override
    public io.apicurio.registry.storage.dto.ContractRuleSetDto getGlobalContractRuleset() {
        return proxy(storage -> storage.getGlobalContractRuleset());
    }

    @Override
    public void setGlobalContractRuleset(io.apicurio.registry.storage.dto.ContractRuleSetDto ruleset) {
        throw new io.apicurio.registry.storage.error.RegistryStorageException(
                "Global contract ruleset writes are not supported in read-only storage");
    }

    @Override
    public void deleteGlobalContractRuleset() {
        throw new io.apicurio.registry.storage.error.RegistryStorageException(
                "Global contract ruleset writes are not supported in read-only storage");
    }

    @Override
    public void insertContractAuditEntry(io.apicurio.registry.storage.dto.ContractAuditEntryDto entry) {
        throw new io.apicurio.registry.storage.error.RegistryStorageException(
                "Contract audit log writes are not supported in read-only storage");
    }

    @Override
    public java.util.List<io.apicurio.registry.storage.dto.ContractAuditEntryDto> getContractAuditLog(
            String groupId, String artifactId, int offset, int limit) {
        return proxy(storage -> storage.getContractAuditLog(groupId, artifactId, offset, limit));
    }

    @Override
    public List<String> getArtifactVersions(String groupId, String artifactId) {
        return proxy(storage -> storage.getArtifactVersions(groupId, artifactId));
    }

    @Override
    public List<String> getArtifactVersions(String groupId, String artifactId, Set<VersionState> behavior) {
        return proxy(storage -> storage.getArtifactVersions(groupId, artifactId, behavior));
    }

    @Override
    public StoredArtifactVersionDto getArtifactVersionContent(long globalId) {
        return proxy(storage -> storage.getArtifactVersionContent(globalId));
    }

    @Override
    public StoredArtifactVersionDto getArtifactVersionContent(String groupId, String artifactId,
                                                              String version) {
        return proxy(storage -> storage.getArtifactVersionContent(groupId, artifactId, version));
    }

    @Override
    public ArtifactVersionMetaDataDto getArtifactVersionMetaData(String groupId, String artifactId,
                                                                 String version) {
        return proxy(storage -> storage.getArtifactVersionMetaData(groupId, artifactId, version));
    }

    @Override
    public ArtifactVersionMetaDataDto getArtifactVersionMetaData(Long globalId)
            throws VersionNotFoundException, RegistryStorageException {
        return proxy(storage -> storage.getArtifactVersionMetaData(globalId));
    }

    @Override
    public VersionWithArtifactMetaDataDto getArtifactVersionWithArtifactMetaData(Long globalId)
            throws VersionNotFoundException, RegistryStorageException {
        return proxy(storage -> storage.getArtifactVersionWithArtifactMetaData(globalId));
    }

    @Override
    public List<ArtifactMetaDataDto> getArtifactsMetaData(Collection<GA> artifacts) throws RegistryStorageException {
        return proxy(storage -> storage.getArtifactsMetaData(artifacts));
    }

    @Override
    public ArtifactVersionMetaDataDto getArtifactVersionMetaDataByVersionOrder(String groupId,
            String artifactId, int versionOrder)
            throws VersionNotFoundException, RegistryStorageException {
        return proxy(storage -> storage.getArtifactVersionMetaDataByVersionOrder(groupId, artifactId,
                versionOrder));
    }

    @Override
    public List<RuleType> getGlobalRules() {
        return proxy(RegistryStorage::getGlobalRules);
    }

    @Override
    public RuleConfigurationDto getGlobalRule(RuleType rule) {
        return proxy(storage -> storage.getGlobalRule(rule));
    }

    @Override
    public List<String> getGroupIds(Integer limit) {
        return proxy(storage -> storage.getGroupIds(limit));
    }

    @Override
    public GroupMetaDataDto getGroupMetaData(String groupId) {
        return proxy(storage -> storage.getGroupMetaData(groupId));
    }

    @Override
    public void exportData(String groupId, Function<Entity, Void> handler) {
        proxyAction(storage -> storage.exportData(groupId, handler));
    }

    @Override
    public long countArtifacts() {
        return proxy(RegistryStorage::countArtifacts);
    }

    @Override
    public long countActiveArtifactVersions(String groupId, String artifactId) {
        return proxy(storage -> storage.countActiveArtifactVersions(groupId, artifactId));
    }

    @Override
    public long countArtifactVersions(String groupId, String artifactId) {
        return proxy(storage -> storage.countArtifactVersions(groupId, artifactId));
    }

    @Override
    public long countTotalArtifactVersions() {
        return proxy(RegistryStorage::countTotalArtifactVersions);
    }

    @Override
    public List<RoleMappingDto> getRoleMappings() {
        return proxy(RegistryStorage::getRoleMappings);
    }

    @Override
    public RoleMappingSearchResultsDto searchRoleMappings(int offset, int limit)
            throws RegistryStorageException {
        return proxy(storage -> storage.searchRoleMappings(offset, limit));
    }

    @Override
    public RoleMappingDto getRoleMapping(String principalId) {
        return proxy(storage -> storage.getRoleMapping(principalId));
    }

    @Override
    public String getRoleForPrincipal(String principalId) {
        return proxy(storage -> storage.getRoleForPrincipal(principalId));
    }

    @Override
    public PeerDto getPeer(String peerId) {
        return proxy(storage -> storage.getPeer(peerId));
    }

    @Override
    public List<PeerDto> getPeers() {
        return proxy(RegistryStorage::getPeers);
    }

    @Override
    public PeerSearchResultsDto searchPeers(int offset, int limit) throws RegistryStorageException {
        return proxy(storage -> storage.searchPeers(offset, limit));
    }

    @Override
    public DynamicConfigPropertyDto getRawConfigProperty(String propertyName) {
        return proxy(storage -> storage.getRawConfigProperty(propertyName));
    }

    @Override
    public List<DynamicConfigPropertyDto> getStaleConfigProperties(Instant since) {
        return proxy(storage -> storage.getStaleConfigProperties(since));
    }

    @Override
    public ContentWrapperDto getContentByReference(ArtifactReferenceDto reference) {
        return proxy(storage -> storage.getContentByReference(reference));
    }

    @Override
    public boolean isContentExists(String contentHash) {
        return proxy(storage -> storage.isContentExists(contentHash));
    }

    @Override
    public boolean isArtifactRuleExists(String groupId, String artifactId, RuleType rule) {
        return proxy(storage -> storage.isArtifactRuleExists(groupId, artifactId, rule));
    }

    @Override
    public boolean isGlobalRuleExists(RuleType rule) {
        return proxy(storage -> storage.isGlobalRuleExists(rule));
    }

    @Override
    public boolean isRoleMappingExists(String principalId) {
        return proxy(storage -> storage.isRoleMappingExists(principalId));
    }

    @Override
    public boolean isPeerExists(String peerId) {
        return proxy(storage -> storage.isPeerExists(peerId));
    }

    @Override
    public Optional<Long> contentIdFromHash(String contentHash) {
        return proxy(storage -> storage.contentIdFromHash(contentHash));
    }

    @Override
    public boolean isArtifactExists(String groupId, String artifactId) {
        return proxy(storage -> storage.isArtifactExists(groupId, artifactId));
    }

    @Override
    public boolean isEmpty() {
        return proxy(storage -> storage.isEmpty());
    }

    @Override
    public boolean isGroupExists(String groupId) {
        return proxy(storage -> storage.isGroupExists(groupId));
    }

    @Override
    public List<Long> getContentIdsReferencingArtifactVersion(String groupId, String artifactId,
                                                              String version) {
        return proxy(
                storage -> storage.getContentIdsReferencingArtifactVersion(groupId, artifactId, version));
    }

    @Override
    public List<Long> getGlobalIdsReferencingArtifactVersion(String groupId, String artifactId,
                                                             String version) {
        return proxy(storage -> storage.getGlobalIdsReferencingArtifactVersion(groupId, artifactId, version));
    }

    @Override
    public List<Long> getGlobalIdsReferencingArtifact(String groupId, String artifactId) {
        return proxy(storage -> storage.getGlobalIdsReferencingArtifact(groupId, artifactId));
    }

    @Override
    public List<ArtifactReferenceDto> getInboundArtifactReferences(String groupId, String artifactId,
                                                                   String version) {
        return proxy(storage -> storage.getInboundArtifactReferences(groupId, artifactId, version));
    }

    @Override
    public boolean isArtifactVersionExists(String groupId, String artifactId, String version) {
        return proxy(storage -> storage.isArtifactVersionExists(groupId, artifactId, version));
    }

    @Override
    public GroupSearchResultsDto searchGroups(Set<SearchFilter> filters, OrderBy orderBy,
                                              OrderDirection orderDirection, Integer offset, Integer limit) {
        return proxy(storage -> storage.searchGroups(filters, orderBy, orderDirection, offset, limit));
    }

    @Override
    public List<CommentDto> getArtifactVersionComments(String groupId, String artifactId, String version) {
        return proxy(storage -> storage.getArtifactVersionComments(groupId, artifactId, version));
    }

    @Override
    public VersionState getArtifactVersionState(String groupId, String artifactId, String version) {
        return proxy(storage -> storage.getArtifactVersionState(groupId, artifactId, version));
    }

    @Override
    public DynamicConfigPropertyDto getConfigProperty(String propertyName) {
        return proxy(storage -> storage.getConfigProperty(propertyName));
    }

    @Override
    public List<DynamicConfigPropertyDto> getConfigProperties() {
        return proxy(DynamicConfigStorage::getConfigProperties);
    }

    @Override
    public BranchMetaDataDto getBranchMetaData(GA ga, BranchId branchId) {
        return proxy(storage -> storage.getBranchMetaData(ga, branchId));
    }

    @Override
    public BranchSearchResultsDto getBranches(GA ga, int offset, int limit) {
        return proxy(storage -> storage.getBranches(ga, offset, limit));
    }

    @Override
    public VersionSearchResultsDto getBranchVersions(GA ga, BranchId branchId, int offset, int limit) {
        return proxy(storage -> storage.getBranchVersions(ga, branchId, offset, limit));
    }

    @Override
    public GAV getBranchTip(GA ga, BranchId branchId, Set<VersionState> behavior) {
        return proxy(storage -> storage.getBranchTip(ga, branchId, behavior));
    }

    @Override
    public void forEachVersion(long sinceTimestamp, Consumer<VersionContentDto> consumer) {
        proxyAction(storage -> storage.forEachVersion(sinceTimestamp, consumer));
    }

    @Override
    public void forEachVersion(Consumer<VersionContentDto> consumer) {
        proxyAction(storage -> storage.forEachVersion(consumer));
    }

    @Override
    public List<ArtifactVersionMetaDataDto> getVersionsModifiedSince(long sinceTimestamp) {
        return proxy(storage -> storage.getVersionsModifiedSince(sinceTimestamp));
    }

    @Override
    public long countVersionsModifiedSince(long sinceTimestamp) {
        return proxy(storage -> storage.countVersionsModifiedSince(sinceTimestamp));
    }

    @Override
    public long getLatestVersionTimestamp() {
        return proxy(RegistryStorage::getLatestVersionTimestamp);
    }

    @Override
    public List<Long> getAllVersionGlobalIds() {
        return proxy(RegistryStorage::getAllVersionGlobalIds);
    }

    @Override
    public String triggerSnapshotCreation() throws RegistryStorageException {
        return proxy((RegistryStorage::triggerSnapshotCreation));
    }

    @Override
    public String createSnapshot(String snapshotLocation) throws RegistryStorageException {
        return proxy((storage -> storage.createSnapshot(snapshotLocation)));
    }

    @Override
    public String createEvent(OutboxEvent event) {
        return proxy((storage -> storage.createEvent(event)));
    }

    @Override
    public boolean supportsDatabaseEvents() {
        return proxy((RegistryStorage::supportsDatabaseEvents));
    }
}
