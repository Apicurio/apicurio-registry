package io.apicurio.registry.storage.impl.sql;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.apicurio.common.apps.config.DynamicConfigPropertyDto;
import io.apicurio.common.apps.config.Info;
import io.apicurio.registry.content.TypedContent;
import io.apicurio.registry.content.extract.NoopStructuredContentExtractor;
import io.apicurio.registry.content.extract.StructuredContentExtractor;
import io.apicurio.registry.content.extract.StructuredElement;
import io.apicurio.registry.core.System;
import io.apicurio.registry.events.ArtifactCreated;
import io.apicurio.registry.contracts.ContractLabels;
import io.apicurio.registry.events.ContractMetadataUpdated;
import io.apicurio.registry.events.ContractRulesetConfigured;
import io.apicurio.registry.events.ContractStatusChanged;
import io.apicurio.registry.events.ImportEvents;
import io.apicurio.registry.model.BranchId;
import io.apicurio.registry.model.GA;
import io.apicurio.registry.model.GAV;
import io.apicurio.registry.model.VersionId;
import io.apicurio.registry.references.ReferenceResolutionConfig;
import io.apicurio.registry.rest.RestConfig;
import io.apicurio.registry.semver.SemVerConfigProperties;
import io.apicurio.registry.storage.RegistryStorage;
import io.apicurio.registry.storage.StorageBehaviorProperties;
import io.apicurio.registry.storage.StorageEvent;
import io.apicurio.registry.storage.StorageEventType;
import io.apicurio.registry.storage.dto.*;
import io.apicurio.registry.storage.error.ArtifactAlreadyExistsException;
import io.apicurio.registry.storage.error.ArtifactNotFoundException;
import io.apicurio.registry.storage.error.ContractStateConflictException;
import io.apicurio.registry.storage.error.CommitFailedException;
import io.apicurio.registry.storage.error.ContentNotFoundException;
import io.apicurio.registry.storage.error.GroupAlreadyExistsException;
import io.apicurio.registry.storage.error.GroupNotFoundException;
import io.apicurio.registry.storage.error.RegistryStorageException;
import io.apicurio.registry.storage.error.RuleAlreadyExistsException;
import io.apicurio.registry.storage.error.RuleNotFoundException;
import io.apicurio.registry.storage.error.VersionAlreadyExistsException;
import io.apicurio.registry.storage.error.VersionNotFoundException;
import io.apicurio.registry.storage.impl.sql.jdb.Handle;
import io.apicurio.registry.storage.impl.sql.mappers.DatabaseLockMapper;
import io.apicurio.registry.storage.impl.sql.repositories.*;
import io.apicurio.registry.storage.importing.DataImporter;
import io.apicurio.registry.storage.importing.v2.SqlDataUpgrader;
import io.apicurio.registry.storage.importing.v3.SqlDataImporter;
import io.apicurio.registry.types.RuleType;
import io.apicurio.registry.types.VersionState;
import io.apicurio.registry.types.provider.ArtifactTypeUtilProviderFactory;
import io.apicurio.registry.utils.IoUtil;
import io.apicurio.registry.utils.impexp.Entity;
import io.apicurio.registry.utils.impexp.EntityInputStream;
import io.apicurio.registry.utils.impexp.ManifestEntity;
import io.apicurio.registry.utils.impexp.v3.ArtifactEntity;
import io.apicurio.registry.utils.impexp.v3.ArtifactRuleEntity;
import io.apicurio.registry.utils.impexp.v3.ArtifactVersionEntity;
import io.apicurio.registry.utils.impexp.v3.BranchEntity;
import io.apicurio.registry.utils.impexp.v3.CommentEntity;
import io.apicurio.registry.utils.impexp.v3.ContentEntity;
import io.apicurio.registry.utils.impexp.v3.ContractRuleEntity;
import io.apicurio.registry.utils.impexp.v3.GlobalRuleEntity;
import io.apicurio.registry.utils.impexp.v3.GroupEntity;
import io.apicurio.registry.utils.impexp.v3.GroupRuleEntity;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.enterprise.event.Event;
import jakarta.inject.Inject;
import org.apache.commons.lang3.tuple.ImmutablePair;
import org.apache.commons.lang3.tuple.Pair;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.slf4j.Logger;

import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.HashMap;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

import static io.apicurio.common.apps.config.ConfigPropertyCategory.CATEGORY_STORAGE;
import static io.apicurio.registry.metrics.MetricsConstants.STORAGE_STRUCTURED_CONTENT_INDEX_FAILURES;
import static io.apicurio.registry.metrics.MetricsConstants.STORAGE_STRUCTURED_CONTENT_INDEX_FAILURES_DESCRIPTION;
import static io.apicurio.registry.storage.impl.sql.RegistryContentUtils.normalizeGroupId;
import static io.apicurio.registry.storage.impl.sql.StructuredContentIndexUtils.elementType;
import static io.apicurio.registry.storage.impl.sql.StructuredContentIndexUtils.elementValue;
import static io.apicurio.registry.storage.impl.sql.StructuredContentIndexUtils.isIndexable;
import static io.apicurio.registry.storage.impl.sql.StructuredContentIndexUtils.rowKey;
import static io.apicurio.registry.utils.StringUtil.asLowerCase;
import static io.apicurio.registry.utils.StringUtil.limitStr;
import static io.apicurio.registry.utils.StringUtil.sanitizeForLog;

/**
 * A SQL implementation of the {@link RegistryStorage} interface. This impl does not use any ORM technology -
 * it simply uses native SQL for all operations.
 */
public abstract class AbstractSqlRegistryStorage implements RegistryStorage {

    /**
     * Key of the PostgreSQL advisory lock that serializes database initialization and upgrade across
     * replicas (hash of "apicurio-init"). Used by {@link PostgreSQLSqlStatements} and by the tests.
     */
    public static final long INIT_LOCK_KEY = 1886352239L;

    /**
     * Name of the named lock (MySQL GET_LOCK, SQL Server sp_getapplock) that serializes database
     * initialization and upgrade across replicas. Used by {@link MySQLSqlStatements},
     * {@link SQLServerSqlStatements} and by the tests.
     */
    public static final String INIT_LOCK_NAME = "apicurio_init_lock";

    private static final int DB_VERSION = Integer
            .parseInt(IoUtil.toString(AbstractSqlRegistryStorage.class.getResourceAsStream("db-version")));

    static int getDbVersion() {
        return DB_VERSION;
    }

    private static final ObjectMapper mapper = new ObjectMapper();

    static {
        mapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        mapper.configure(DeserializationFeature.FAIL_ON_IGNORED_PROPERTIES, true);
    }


    @Inject
    Logger log;

    @Inject
    System system;

    @Inject
    SqlStatements sqlStatements;

    @Inject
    SecurityIdentity securityIdentity;

    HandleFactory handles;

    @Inject
    StorageBehaviorProperties storageBehaviorProps;

    @Inject
    RegistryStorageContentUtils utils;

    @Inject
    SemVerConfigProperties semVerConfigProps;

    @Inject
    RestConfig restConfig;

    @Inject
    ArtifactTypeUtilProviderFactory typeProviderFactory;

    @Inject
    MeterRegistry metrics;

    @ConfigProperty(name = ReferenceResolutionConfig.MAX_DEPTH_PROPERTY,
            defaultValue = ReferenceResolutionConfig.DEFAULT_MAX_DEPTH_STRING)
    @Info(category = CATEGORY_STORAGE, description = "Maximum depth a reference graph may be resolved to. Most resolution fails when a graph is deeper than this. Resolution during content storage and lookup by content still truncates with a warning.", availableSince = "3.0.6")
    int maxReferenceDepth;

    protected SqlStatements sqlStatements() {
        return sqlStatements;
    }

    @ConfigProperty(name = "apicurio.sql.init", defaultValue = "true")
    @Info(category = CATEGORY_STORAGE, description = "SQL init", availableSince = "2.0.0.Final")
    boolean initDB;

    @ConfigProperty(name = "apicurio.sql.db-schema", defaultValue = "*")
    @Info(category = CATEGORY_STORAGE, description = "Database schema name (only needed when running two instances of Registry against the same database, in multiple schemas)", availableSince = "3.0.6")
    String dbSchema;

    @Inject
    @ConfigProperty(name = "apicurio.events.kafka.topic", defaultValue = "registry-events")
    @Info(category = CATEGORY_STORAGE, description = "Storage event topic")
    String eventsTopic;

    @ConfigProperty(name = "apicurio.storage.enable-automatic-group-creation", defaultValue = "true")
    @Info(category = CATEGORY_STORAGE, description = "Enable automatic creation of group when creating an artifact", availableSince = "3.0.15")
    boolean enableAutomaticGroupCreation;

    @Inject
    Event<SqlStorageEvent> sqlStorageEvent;

    @Inject
    Event<StorageEvent> storageEvent;

    @Inject
    Event<SqlOutboxEvent> outboxEvent;

    // Repository instances - one set per storage instance (not shared CDI singletons)
    SqlArtifactRepository artifactRepository;
    SqlVersionRepository versionRepository;
    SqlGroupRepository groupRepository;
    SqlBranchRepository branchRepository;
    SqlRuleRepository ruleRepository;
    SqlContentRepository contentRepository;
    SqlSearchRepository searchRepository;
    SqlCommentRepository commentRepository;
    SqlConfigRepository configRepository;
    SqlRoleMappingRepository roleMappingRepository;
    SqlPeerRepository peerRepository;
    SqlDownloadRepository downloadRepository;
    SqlSequenceRepository sequenceRepository;
    SqlExportRepository exportRepository;
    SqlEventRepository eventRepository;
    SqlCleanupRepository cleanupRepository;
    SqlContractRuleRepository contractRuleRepository;
    SqlContractAuditRepository contractAuditRepository;
    SqlUsageRepository usageRepository;

    private volatile boolean isReady = false;
    private volatile Instant isAliveLastCheck = Instant.MIN;
    private volatile boolean isAliveCached = false;

    /**
     * @param emitStorageReadyEvent The concrete implementation needs to tell AbstractSqlRegistryStorage
     *            whether it should fire {@see io.apicurio.registry.storage.StorageEvent} in addition to
     *            {@see io.apicurio.registry.storage.impl.sql.SqlStorageEvent}. Multiple storage
     *            implementations may be present at the same time (in particular when using KafkaSQL
     *            persistence), but only the single {@see io.apicurio.registry.types.Current} one may fire the
     *            former event.
     */
    protected void initialize(HandleFactory handleFactory, boolean emitStorageReadyEvent) {
        this.handles = handleFactory;

        // Create a fresh set of repository instances for this storage
        createRepositories(handleFactory);

        log.info("SqlRegistryStorage constructed successfully.");

        handles.withHandleNoException((handle) -> {
            if (initDB) {
                initializeDatabaseUnderLock(handle);
            } else {
                if (!isDatabaseInitializedRaw(handle)) {
                    log.error(
                            "Database not initialized.  Please use the DDL scripts to initialize the database before starting the application.");
                    throw new RuntimeException("Database not initialized.");
                }

                if (!isDatabaseCurrentRaw(handle)) {
                    log.error(
                            "Detected an old version of the database.  Please use the DDL upgrade scripts to bring your database up to date.");
                    throw new RuntimeException("Database not upgraded.");
                }
            }
            return null;
        });

        // If using H2, we need to initialize the sequence counters by querying for
        // the current max value of each in the DB.
        if (isH2()) {
            handles.withHandleNoException((handle) -> {
                sequenceRepository.initializeSequenceCounters(handle);
                return null;
            });
        }

        isReady = true;
        SqlStorageEvent initializeEvent = new SqlStorageEvent();
        initializeEvent.setType(SqlStorageEventType.READY);
        sqlStorageEvent.fire(initializeEvent);
        if (emitStorageReadyEvent) {
            /*
             * In cases where the observer of the event also injects the source bean, such as the
             * io.apicurio.registry.ImportLifecycleBean, a kind of recursion may happen. This is because the
             * event is fired in the @PostConstruct method, and is being processed in the same thread. We
             * avoid this by processing the event asynchronously. Note that this requires the
             * jakarta.enterprise.event.ObservesAsync annotation on the receiving side. If this becomes
             * cumbersome, try using ManagedExecutor.
             */
            storageEvent.fireAsync(StorageEvent.builder().type(StorageEventType.READY).build());
        }
    }

    /**
     * Initializes or upgrades the database while holding the initialization lock, so that multiple replicas
     * starting at the same time do not race. The lock is session-scoped on every database, so it stays held
     * across the commit: the schema work is committed (or rolled back on failure) before the lock is
     * released, and the replica that acquires the lock next never sees an uncommitted or half-applied schema.
     */
    void initializeDatabaseUnderLock(Handle handle) throws SQLException {
        // Acquire database lock to prevent race conditions when multiple replicas
        // attempt to initialize or upgrade the database simultaneously
        log.info("Acquiring database initialization lock...");
        Integer lockResult = handle.createQuery(this.sqlStatements.acquireInitLock())
                .map(DatabaseLockMapper.instance).one();
        verifyInitLockAcquired(lockResult);
        log.info("Database initialization lock acquired (result: {}).", lockResult);

        try {
            if (!isDatabaseInitializedRaw(handle)) {
                log.info("Database not initialized.");
                initializeDatabaseRaw(handle);
            } else {
                log.info("Database was already initialized, skipping.");
            }

            if (!isDatabaseCurrentRaw(handle)) {
                log.info("Old database version detected, upgrading.");
                upgradeDatabaseRaw(handle);
            }

            // Commit the schema work before the lock is released (in the finally block below), so
            // the replica that acquires the lock next always sees the committed schema.
            // Once this commit has run, a later rollback (explicit, or the one the handle factory
            // issues when the callback fails) only undoes work done after this point, not the
            // schema work above. That only matters because the lock release still runs on this
            // handle after the commit; see Handle.commit().
            handle.commit();
        } catch (Exception e) {
            // Roll back explicitly, before the lock is released below, so no replica sees a
            // half-applied schema. This is not deferred to the handle factory with
            // handle.setRollback(true): on PostgreSQL a failed statement aborts the transaction,
            // so pg_advisory_unlock() in the finally block would fail with "current transaction is
            // aborted" and leave the session lock held on this pooled connection.
            try {
                handle.rollback();
            } catch (Exception rollbackFailure) {
                e.addSuppressed(rollbackFailure);
            }
            throw e;
        } finally {
            // Always release the lock, even if initialization or upgrade fails
            log.info("Releasing database initialization lock...");
            handle.createQuery(this.sqlStatements.releaseInitLock()).map(DatabaseLockMapper.instance).one();
            log.info("Database initialization lock released.");
        }
    }

    /**
     * Fails startup if the database initialization lock was not acquired. Each dialect's acquireInitLock()
     * returns zero or a positive value on success (SQL Server sp_getapplock returns 0 or 1) and a negative
     * value on timeout or error (e.g. sp_getapplock -1 timeout, -999 error). Continuing without the lock
     * would reintroduce the initialization race between replicas.
     */
    static void verifyInitLockAcquired(Integer lockResult) {
        if (lockResult == null || lockResult < 0) {
            throw new RegistryStorageException(
                    "Could not acquire the database initialization lock (result: " + lockResult + ").");
        }
    }

    /**
     * Creates a fresh set of repository instances for this storage, each bound to the given HandleFactory.
     * This ensures blue/green storages have independent repository instances with no shared mutable state.
     */
    protected void createRepositories(HandleFactory handleFactory) {
        // Level 0: no inter-repository dependencies
        sequenceRepository = new SqlSequenceRepository(handleFactory, sqlStatements, log);
        configRepository = new SqlConfigRepository(handleFactory, sqlStatements, log);
        roleMappingRepository = new SqlRoleMappingRepository(handleFactory, sqlStatements, log);
        peerRepository = new SqlPeerRepository(handleFactory, sqlStatements, log);
        downloadRepository = new SqlDownloadRepository(handleFactory, sqlStatements, log);
        eventRepository = new SqlEventRepository(handleFactory, sqlStatements, log, eventsTopic);
        usageRepository = new SqlUsageRepository(handleFactory, sqlStatements);
        exportRepository = new SqlExportRepository(handleFactory, sqlStatements, log, eventsTopic);
        searchRepository = new SqlSearchRepository(handleFactory, sqlStatements, log, restConfig);

        // Level 1: depend on level 0
        contentRepository = new SqlContentRepository(handleFactory, sqlStatements, log,
                sequenceRepository, utils, maxReferenceDepth);
        groupRepository = new SqlGroupRepository(handleFactory, sqlStatements, log,
                securityIdentity, outboxEvent, restConfig);

        // Level 2: depend on level 1
        artifactRepository = new SqlArtifactRepository(handleFactory, sqlStatements, log,
                securityIdentity, outboxEvent, groupRepository, contentRepository);

        // Level 3: depend on level 2
        branchRepository = new SqlBranchRepository(handleFactory, sqlStatements, log,
                securityIdentity, artifactRepository, semVerConfigProps, restConfig);
        ruleRepository = new SqlRuleRepository(handleFactory, sqlStatements, log,
                outboxEvent, artifactRepository, groupRepository);

        // Level 4: depend on level 3
        versionRepository = new SqlVersionRepository(handleFactory, sqlStatements, log,
                securityIdentity, outboxEvent, branchRepository, artifactRepository,
                contentRepository, sequenceRepository, utils);
        cleanupRepository = new SqlCleanupRepository(handleFactory, sqlStatements, log, ruleRepository);

        // Level 4.5: depend on level 4 (versionRepository)
        contractRuleRepository = new SqlContractRuleRepository(handleFactory, sqlStatements, log,
                versionRepository);
        contractAuditRepository = new SqlContractAuditRepository(handleFactory, sqlStatements, log);

        // Level 5: depend on level 4
        commentRepository = new SqlCommentRepository(handleFactory, sqlStatements, log,
                securityIdentity, versionRepository, sequenceRepository);
    }

    /**
     * @return true if the database has already been initialized
     */
    protected boolean isDatabaseInitializedRaw(Handle handle) {
        log.info("Checking to see if the DB is initialized.");
        if ("*".equals(dbSchema)) {
            int count = handle.createQuery(this.sqlStatements.isDatabaseInitialized()).mapTo(Integer.class)
                    .one();
            return count > 0;
        } else {
            int count = handle.createQuery(this.sqlStatements.isDatabaseSchemaInitialized()).bind(0, dbSchema)
                    .mapTo(Integer.class).one();
            return count > 0;
        }
    }

    /**
     * @return true if the database has already been initialized
     */
    protected boolean isDatabaseCurrentRaw(Handle handle) {
        log.info("Checking to see if the DB is up-to-date.");
        log.info("Build's DB version is {}", DB_VERSION);
        int version = this.getDatabaseVersionRaw(handle);

        // Fast-fail if we try to run Registry v3 against a v2 DB.
        if (version < 100) {
            String message = "[Apicurio Registry 3.x] Detected legacy 2.x database.  Automatic upgrade from 2.x to 3.x is not supported.  Please see documentation for migration instructions.";
            log.error("--------------------------");
            log.error(message);
            log.error("--------------------------");
            throw new RuntimeException(message);
        }

        // Fast-fail if we try to run an older Registry against a newer database schema.
        if (version > DB_VERSION) {
            String message = String.format(
                    "Detected database schema version '%d' which is newer than the build's database version '%d'. Starting an older version of the registry against a newer database schema is not supported.",
                    version, DB_VERSION);
            log.error("--------------------------");
            log.error(message);
            log.error("--------------------------");
            throw new RuntimeException(message);
        }

        return version == DB_VERSION;
    }

    protected void initializeDatabaseRaw(Handle handle) {
        log.info("Initializing the Apicurio Registry database.");
        log.info("\tDatabase type: " + this.sqlStatements.dbType());

        final List<String> statements = this.sqlStatements.databaseInitialization();
        log.debug("---");

        statements.forEach(statement -> {
            log.debug(statement);
            handle.createUpdate(statement).execute();
        });
        log.debug("---");
    }

    /**
     * Upgrades the database by executing a number of DDL statements found in DB-specific DDL upgrade scripts.
     */
    protected void upgradeDatabaseRaw(Handle handle) {
        log.info("Upgrading the Apicurio Hub API database.");

        int fromVersion = this.getDatabaseVersionRaw(handle);
        int toVersion = DB_VERSION;

        if (fromVersion > toVersion) {
            String message = String.format(
                    "Detected database schema version '%d' which is newer than the build's database version '%d'. Starting an older version of the registry against a newer database schema is not supported.",
                    fromVersion, toVersion);
            log.error("--------------------------");
            log.error(message);
            log.error("--------------------------");
            throw new RuntimeException(message);
        }

        log.info("\tDatabase type: {}", this.sqlStatements.dbType());
        log.info("\tFrom Version:  {}", fromVersion);
        log.info("\tTo Version:    {}", toVersion);

        final List<String> statements = this.sqlStatements.databaseUpgrade(fromVersion, toVersion);
        log.debug("---");
        statements.forEach(statement -> {
            log.debug(statement);

            if (statement.startsWith("UPGRADER:")) {
                String cname = statement.substring(9).trim();
                applyUpgraderRaw(handle, cname);
            } else {
                handle.createUpdate(statement).execute();
            }
        });
        log.debug("---");
    }

    /**
     * Instantiates an instance of the given upgrader class and then invokes it. Used to perform advanced
     * upgrade logic when upgrading the DB (logic that cannot be handled in simple SQL statements).
     *
     * @param handle
     * @param cname
     */
    private void applyUpgraderRaw(Handle handle, String cname) {
        try {
            @SuppressWarnings("unchecked")
            Class<IDbUpgrader> upgraderClass = (Class<IDbUpgrader>) Class.forName(cname);
            IDbUpgrader upgrader = upgraderClass.getConstructor().newInstance();
            upgrader.upgrade(handle);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Reuturns the current DB version by selecting the value in the 'apicurio' table.
     */
    protected int getDatabaseVersionRaw(Handle handle) {
        try {
            int version = handle.createQuery(this.sqlStatements.getDatabaseVersion()).bind(0, "db_version")
                    .mapTo(Integer.class).one();
            return version;
        } catch (Exception e) {
            log.error("Error getting DB version.", e);
            return 0;
        }
    }

    @Override
    public boolean isReady() {
        return isReady;
    }

    @Override
    public boolean isAlive() {
        if (!isReady) {
            return false;
        }
        if (Instant.now().isAfter(isAliveLastCheck.plus(Duration.ofSeconds(2)))) { // Tradeoff between
                                                                                   // reducing load on the DB
                                                                                   // and responsiveness: 2s
            isAliveLastCheck = Instant.now();
            try {
                getGlobalRules();
                isAliveCached = true;
            } catch (Exception ex) {
                isAliveCached = false;
            }
        }
        return isAliveCached;
    }

    @Override
    public boolean isReadOnly() {
        return false;
    }

    @Override
    public String storageName() {
        return "sql";
    }

    @Override
    public ContentWrapperDto getContentById(long contentId)
            throws ContentNotFoundException, RegistryStorageException {

        return contentRepository.getContentById(contentId);
    }

    @Override
    public ContentWrapperDto getContentAndArtifactTypeById(long contentId)
            throws ContentNotFoundException, RegistryStorageException {

        return contentRepository.getContentAndArtifactTypeById(contentId);
    }

    public ContentWrapperDto getContentByIdRaw(Handle handle, long contentId)
            throws ContentNotFoundException, RegistryStorageException {
        return contentRepository.getContentByIdRaw(handle, contentId);
    }

    @Override
    public ContentWrapperDto getContentByHash(String contentHash)
            throws ContentNotFoundException, RegistryStorageException {

        return contentRepository.getContentByHash(contentHash);
    }

    @Override
    public List<ArtifactVersionMetaDataDto> getArtifactVersionsByContentId(long contentId) {

        return versionRepository.getArtifactVersionsByContentId(contentId);
    }

    /**
     * @see RegistryStorage#getEnabledArtifactContentIds(String, String)
     */
    @Override
    public List<Long> getEnabledArtifactContentIds(String groupId, String artifactId) {

        return contentRepository.getEnabledArtifactContentIds(groupId, artifactId);
    }

    @Override
    public Pair<ArtifactMetaDataDto, ArtifactVersionMetaDataDto> createArtifact(String groupId,
            String artifactId, String artifactType, EditableArtifactMetaDataDto artifactMetaData,
            String version, ContentWrapperDto versionContent, EditableVersionMetaDataDto versionMetaData,
            List<String> versionBranches, boolean versionIsDraft, boolean dryRun, String owner)
            throws RegistryStorageException {

        log.debug("Inserting an artifact row for: {} {}", groupId, artifactId);

        Date createdOn = new Date();

        EditableArtifactMetaDataDto amd = artifactMetaData == null
            ? EditableArtifactMetaDataDto.builder().build() : artifactMetaData;

        // Create the group if it doesn't exist yet.
        ensureGroupForNewArtifact(groupId, createdOn, owner);

        // Ensure the content exists. If this is a dryRun, or if the create fails, this
        // could result in orphaned content. That's OK because we have an async process
        // that will later delete any orphaned content.
        long cid = -1;
        if (versionContent != null) {
            // Put the content in the DB and get the unique content ID back.
            cid = ensureContentAndGetId(artifactType, versionContent, versionIsDraft);
        }
        final long contentId = cid;

        try {
            return handles.withHandle(handle -> {
                // Always roll back the transaction if this is a dryRun
                if (dryRun) {
                    handle.setRollback(true);
                }

                Map<String, String> labels = amd.getLabels();
                String labelsStr = RegistryContentUtils.serializeLabels(labels);

                // Create a row in the artifacts table.
                handle.createUpdate(sqlStatements.insertArtifact()).bind(0, normalizeGroupId(groupId))
                        .bind(1, artifactId).bind(2, artifactType).bind(3, owner).bind(4, createdOn)
                        .bind(5, owner) // modifiedBy
                        .bind(6, createdOn) // modifiedOn
                        .bind(7, limitStr(amd.getName(), 512))
                        .bind(8, limitStr(amd.getDescription(), 1024, true)).bind(9, labelsStr).execute();

                // Insert labels into the "artifact_labels" table
                insertNewArtifactLabelsRaw(handle, groupId, artifactId, labels);

                // Return an artifact metadata dto
                ArtifactMetaDataDto amdDto = ArtifactMetaDataDto.builder().groupId(groupId)
                        .artifactId(artifactId).name(amd.getName()).description(amd.getDescription())
                        .createdOn(createdOn.getTime()).owner(owner).modifiedOn(createdOn.getTime())
                        .modifiedBy(owner).artifactType(artifactType).labels(labels).build();

                // Fired before the first version is created, so ARTIFACT_CREATED precedes
                // ARTIFACT_VERSION_CREATED in the outbox, as on the other storage variants.
                outboxEvent.fire(SqlOutboxEvent.of(ArtifactCreated.of(amdDto)));

                // The artifact was successfully created! Create the version as well, if one was included.
                ImmutablePair<ArtifactMetaDataDto, ArtifactVersionMetaDataDto> pair;
                if (versionContent != null) {
                    // Index the structured content BEFORE creating the version. This ordering used to
                    // keep work out of the legacy globalId sequence-row lock; native ID sequences no
                    // longer hold a lock until commit, so the order is retained only because it is
                    // equivalent. For a new artifact the result is identical to refreshing afterwards: its first version is the 'latest'
                    // branch head and is ENABLED unless it is a draft (in which case nothing is
                    // indexed), its content is exactly versionContent, and there are no prior rows.
                    if (!versionIsDraft) {
                        updateStructuredContentRaw(handle, groupId, artifactId, artifactType, versionContent,
                                false);
                    }
                    ArtifactVersionMetaDataDto vmdDto = createArtifactVersionRaw(handle, true, groupId,
                            artifactId, version, versionMetaData, owner, createdOn, contentId,
                            versionBranches, versionIsDraft);

                    pair = ImmutablePair.of(amdDto, vmdDto);
                } else {
                    pair = ImmutablePair.of(amdDto, null);
                }

                return pair;
            });
        } catch (Exception ex) {
            if (sqlStatements.isPrimaryKeyViolation(ex)) {
                throw new ArtifactAlreadyExistsException(groupId, artifactId);
            }
            throw ex;
        }
    }

    private void ensureGroupForNewArtifact(String groupId, Date createdOn, String owner) {
        if (groupId != null && !isGroupExists(groupId)) {
            if (enableAutomaticGroupCreation) {
                // Only create group metadata for non-default groups.
                ensureGroup(GroupMetaDataDto.builder().groupId(groupId).createdOn(createdOn.getTime())
                        .modifiedOn(createdOn.getTime()).owner(owner).modifiedBy(owner).build());
            } else {
                throw new GroupNotFoundException(groupId);
            }
        }
    }

    private void insertNewArtifactLabelsRaw(Handle handle, String groupId, String artifactId,
            Map<String, String> labels) {
        if (labels != null && !labels.isEmpty()) {
            labels.forEach((k, v) -> {
                handle.createUpdate(sqlStatements.insertArtifactLabel())
                        .bind(0, normalizeGroupId(groupId)).bind(1, artifactId)
                        .bind(2, limitStr(asLowerCase(k), 256))
                        .bind(3, limitStr(asLowerCase(v), 512)).execute();
            });
        }
    }

    /**
     * Extracts structured elements (e.g. Agent Card skills, MCP tool parameters) from the given content
     * and replaces the artifact's rows in the artifact_structured_content table. Only artifact types
     * with a structured content extractor produce rows. Extraction failures are logged and ignored so
     * they never fail the enclosing artifact operation.
     */
    private void updateStructuredContentRaw(Handle handle, String groupId, String artifactId,
            String artifactType, ContentWrapperDto content, boolean deleteExisting) {
        if (artifactType == null || content == null || content.getContent() == null) {
            return;
        }
        StructuredContentExtractor extractor = structuredContentExtractorFor(artifactType);
        if (extractor == null) {
            return;
        }
        List<StructuredElement> elements;
        try {
            elements = extractor.extract(StructuredContentIndexUtils.extractionContent(artifactType, content.getContent()));
        } catch (Exception e) {
            recordStructuredContentIndexFailure(groupId, artifactId, e);
            elements = List.of();
        }
        // SQL failures must roll back the content write; swallowing one leaves PostgreSQL aborted.
        // Skip the DELETE for brand-new artifacts: no prior rows exist, and deleting an empty range
        // acquires InnoDB X gap locks under REPEATABLE READ that deadlock concurrent creates in a new group.
        if (deleteExisting) {
            handle.createUpdate(sqlStatements.deleteArtifactStructuredContent())
                    .bind(0, normalizeGroupId(groupId)).bind(1, artifactId).execute();
        }
        Set<String> seen = new HashSet<>();
        for (StructuredElement element : elements) {
            if (!isIndexable(element)) {
                continue;
            }
            String elementType = elementType(artifactType, element.kind());
            String elementValue = elementValue(element.name());
            if (seen.add(rowKey(elementType, elementValue))) {
                handle.createUpdate(sqlStatements.insertArtifactStructuredContent())
                        .bind(0, normalizeGroupId(groupId)).bind(1, artifactId).bind(2, elementType)
                        .bind(3, elementValue).execute();
            }
        }
    }

    private void refreshStructuredContentRaw(Handle handle, String groupId, String artifactId) {
        String type = artifactRepository.getArtifactMetaData(groupId, artifactId).getArtifactType();
        if (!hasStructuredContentExtractor(type)) {
            return;
        }
        lockArtifactForVersionWrite(handle, groupId, artifactId);
        var selected = handle.createQuery("SELECT v.contentId FROM versions v JOIN branch_versions b"
                + " ON b.groupId = v.groupId AND b.artifactId = v.artifactId AND b.version = v.version"
                + " WHERE v.groupId = ? AND v.artifactId = ? AND b.branchId = 'latest'"
                + " AND v.state NOT IN ('DRAFT', 'DISABLED') ORDER BY b.branchOrder DESC")
                .bind(0, normalizeGroupId(groupId)).bind(1, artifactId).mapTo(Long.class).findFirst();
        // Importers can load versions before branch entities. Index their latest published version
        // provisionally, then refresh again when the actual branch is imported.
        if (selected.isEmpty()) {
            boolean hasBranch = handle.createQuery("SELECT count(*) FROM branches WHERE groupId = ? AND artifactId = ? AND branchId = 'latest'")
                    .bind(0, normalizeGroupId(groupId)).bind(1, artifactId).mapTo(Integer.class).one() > 0;
            if (!hasBranch) {
                selected = handle.createQuery("SELECT v.contentId FROM versions v WHERE v.groupId = ? AND v.artifactId = ?"
                        + " AND v.state NOT IN ('DRAFT', 'DISABLED') ORDER BY v.versionOrder DESC")
                        .bind(0, normalizeGroupId(groupId)).bind(1, artifactId).mapTo(Long.class).findFirst();
            }
        }
        if (selected.isPresent()) {
            updateStructuredContentRaw(handle, groupId, artifactId, type,
                    contentRepository.getContentById(selected.get()), true);
        } else {
            handle.createUpdate(sqlStatements.deleteArtifactStructuredContent())
                    .bind(0, normalizeGroupId(groupId)).bind(1, artifactId).execute();
        }
    }

    /**
     * Reports a failed structured-content index update. Indexing is best-effort - the artifact write
     * succeeds either way - which means the artifact silently stops matching structure-based search
     * filters. Emitting a metric alongside the log line gives operators a way to see how often that
     * happens without grepping logs. groupId and artifactId are user-controlled, so they are sanitized
     * before being logged; the exception is passed through so its stack trace is preserved.
     */
    private void recordStructuredContentIndexFailure(String groupId, String artifactId, Exception e) {
        log.warn("Failed to update structured content for {}/{}. The artifact was written, but it will "
                + "not match structure-based search filters until it is written again.",
                sanitizeForLog(groupId), sanitizeForLog(artifactId), e);
        incrementCounter(STORAGE_STRUCTURED_CONTENT_INDEX_FAILURES,
                STORAGE_STRUCTURED_CONTENT_INDEX_FAILURES_DESCRIPTION);
    }

    private void incrementCounter(String name, String description) {
        if (metrics != null) {
            Counter.builder(name).description(description).register(metrics).increment();
        }
    }

    /**
     * Returns the structured content extractor for the given artifact type, or null when that type does
     * not extract structured content. Providers never return null here - types without structured
     * extraction get {@link NoopStructuredContentExtractor}, so that is what identifies them. Checking
     * for null alone would treat every artifact type as extractable, making the callers do work for
     * types (AVRO, PROTOBUF, ...) that can never produce structured elements.
     */
    private StructuredContentExtractor structuredContentExtractorFor(String artifactType) {
        StructuredContentExtractor extractor = typeProviderFactory.getArtifactTypeProvider(artifactType)
                .getStructuredContentExtractor();
        return extractor instanceof NoopStructuredContentExtractor ? null : extractor;
    }

    /**
     * Returns true when the given artifact type produces structured content. Used to decide whether
     * structured-content work is needed at all, so an unknown artifact type - for which the provider
     * factory throws rather than returning null - answers "no" instead of failing the caller.
     */
    private boolean hasStructuredContentExtractor(String artifactType) {
        if (artifactType == null) {
            return false;
        }
        try {
            return structuredContentExtractorFor(artifactType) != null;
        } catch (Exception e) {
            log.debug("Could not check structured-content extractor for artifact type {}.",
                    sanitizeForLog(artifactType), e);
            return false;
        }
    }

    private ArtifactVersionMetaDataDto createArtifactVersionRaw(Handle handle, boolean firstVersion,
            String groupId, String artifactId, String version, EditableVersionMetaDataDto metaData,
            String owner, Date createdOn, Long contentId, List<String> branches, boolean isDraft) {
        return versionRepository.createArtifactVersionRaw(handle, firstVersion, groupId, artifactId, version,
                metaData, owner, createdOn, contentId, branches, isDraft);
    }

    private Long ensureContentAndGetId(String artifactType, ContentWrapperDto contentDto, boolean isDraft) {
        return contentRepository.ensureContentAndGetId(artifactType, contentDto, isDraft,
                restConfig.isDraftProductionModeEnabled());
    }

    @Override
    public List<String> deleteArtifact(String groupId, String artifactId)
            throws ArtifactNotFoundException, RegistryStorageException {

        return artifactRepository.deleteArtifact(groupId, artifactId);
    }

    @Override
    public void deleteArtifacts(String groupId) throws RegistryStorageException {

        artifactRepository.deleteArtifacts(groupId);
    }

    /**
     * @return the ids of the artifacts in the given group (null for the default group)
     */
    public List<String> getArtifactIdsInGroup(String groupId) {
        return artifactRepository.getArtifactIdsInGroup(groupId);
    }

    @Override
    public ArtifactVersionMetaDataDto createArtifactVersion(String groupId, String artifactId, String version,
            String artifactType, ContentWrapperDto content, EditableVersionMetaDataDto metaData,
            List<String> branches, boolean isDraft, boolean dryRun, String owner)
            throws VersionAlreadyExistsException, RegistryStorageException {

        log.debug("Creating new artifact version for {} {} (version {}).", groupId, artifactId, version);

        Date createdOn = new Date();

        // Put the content in the DB and get the unique content ID back.
        long contentId = ensureContentAndGetId(artifactType, content, isDraft);

        try {
            // Create version and return
            return handles.withHandle(handle -> {
                // Always roll back the transaction if this is a dryRun
                if (dryRun) {
                    handle.setRollback(true);
                }

                lockArtifactForVersionWrite(handle, groupId, artifactId);
                boolean isFirstVersion = countArtifactVersionsRaw(handle, groupId, artifactId) == 0;
                indexNewVersionBeforeGlobalIdRaw(handle, groupId, artifactId, content, isDraft);

                // Now create the version and return the new version metadata.
                return createArtifactVersionRaw(handle, isFirstVersion,
                        groupId, artifactId, version,
                        metaData == null ? EditableVersionMetaDataDto.builder().build() : metaData, owner,
                        createdOn, contentId, branches, isDraft);
            });
        } catch (Exception ex) {
            if (sqlStatements.isPrimaryKeyViolation(ex)) {
                throw new VersionAlreadyExistsException(groupId, artifactId, version);
            }
            throw ex;
        }
    }

    @Override
    public ArtifactVersionMetaDataDto createArtifactVersionIfLatest(String groupId, String artifactId,
            String version, String artifactType, ContentWrapperDto content,
            EditableVersionMetaDataDto metaData, List<String> branches, boolean isDraft, String owner,
            int expectedBaseVersionOrder, EditableArtifactMetaDataDto artifactMetaData) {


        Date createdOn = new Date();
        long contentId = ensureContentAndGetId(artifactType, content, isDraft);

        try {
            return handles.withHandle(handle -> {
                // Lock a stable parent row before selecting the version set. Locking only existing
                // versions lets a waiting statement miss a concurrently inserted version on PostgreSQL.
                lockArtifactForVersionWrite(handle, groupId, artifactId);
                Integer currentMax = handle
                        .createQuery(sqlStatements.selectMaxVersionOrderForUpdate())
                        .bind(0, normalizeGroupId(groupId)).bind(1, artifactId).mapTo(Integer.class)
                        .findFirst()
                        .orElseThrow(() -> new ArtifactNotFoundException(groupId, artifactId));

                // Reject if someone committed in between
                if (currentMax != expectedBaseVersionOrder) {
                    throw new CommitFailedException(groupId, artifactId,
                            "Concurrent commit detected: expected versionOrder "
                                    + expectedBaseVersionOrder + " but found " + currentMax);
                }

                // Safe to proceed — we hold the FOR UPDATE lock
                boolean isFirstVersion = countArtifactVersionsRaw(handle, groupId, artifactId) == 0;
                indexNewVersionBeforeGlobalIdRaw(handle, groupId, artifactId, content, isDraft);
                ArtifactVersionMetaDataDto result = createArtifactVersionRaw(handle, isFirstVersion,
                        groupId, artifactId, version,
                        metaData == null ? EditableVersionMetaDataDto.builder().build() : metaData,
                        owner, createdOn, contentId, branches, isDraft);

                // Atomically update artifact-level metadata in the same transaction
                if (artifactMetaData != null && artifactMetaData.getLabels() != null) {
                    Map<String, String> labels = artifactMetaData.getLabels();
                    handle.createUpdate(sqlStatements.updateArtifactLabels())
                            .bind(0, RegistryContentUtils.serializeLabels(labels))
                            .bind(1, normalizeGroupId(groupId)).bind(2, artifactId).execute();
                    handle.createUpdate(sqlStatements.deleteArtifactLabels())
                            .bind(0, normalizeGroupId(groupId)).bind(1, artifactId).execute();
                    if (!labels.isEmpty()) {
                        labels.forEach((k, v) -> {
                            handle.createUpdate(sqlStatements.insertArtifactLabel())
                                    .bind(0, normalizeGroupId(groupId)).bind(1, artifactId)
                                    .bind(2, limitStr(asLowerCase(k), 256))
                                    .bind(3, limitStr(asLowerCase(v), 512)).execute();
                        });
                    }
                    handle.createUpdate(sqlStatements.updateArtifactModifiedByOn())
                            .bind(0, owner).bind(1, createdOn)
                            .bind(2, normalizeGroupId(groupId)).bind(3, artifactId).execute();
                }

                return result;
            });
        } catch (CommitFailedException ex) {
            throw ex;
        } catch (Exception ex) {
            if (sqlStatements.isPrimaryKeyViolation(ex)) {
                throw new VersionAlreadyExistsException(groupId, artifactId, version);
            }
            throw ex;
        }
    }

    @Override
    public long countActiveArtifactVersions(String groupId, String artifactId)
            throws RegistryStorageException {

        return versionRepository.countActiveArtifactVersions(groupId, artifactId);
    }

    /**
     * Updates the structured-content index for a version that is about to be created on an existing,
     * already-locked artifact. Runs BEFORE createArtifactVersionRaw (originally to stay outside the legacy
     * globalId sequence-row lock; native ID sequences no longer lock until commit). Equivalent to
     * refreshing afterwards: a non-draft version is appended to the end of the 'latest' branch as an
     * ENABLED version, so it becomes the indexed tip with exactly this content; a draft version is only
     * added to the 'drafts' branch and leaves the index unchanged. The stored artifact type is used,
     * not the caller's, matching refreshStructuredContentRaw.
     */
    private void indexNewVersionBeforeGlobalIdRaw(Handle handle, String groupId, String artifactId,
            ContentWrapperDto content, boolean isDraft) {
        if (isDraft) {
            return;
        }
        String type = artifactRepository.getArtifactMetaData(groupId, artifactId).getArtifactType();
        if (hasStructuredContentExtractor(type)) {
            updateStructuredContentRaw(handle, groupId, artifactId, type, content, true);
        }
    }

    private void lockArtifactForVersionWrite(Handle handle,
            String groupId, String artifactId) {
        int count = handle.createUpdate("UPDATE artifacts SET modifiedOn = modifiedOn WHERE groupId = ? AND artifactId = ?")
                .bind(0, normalizeGroupId(groupId)).bind(1, artifactId).execute();
        if (count == 0) {
            throw new ArtifactNotFoundException(groupId, artifactId);
        }
    }

    @Override
    public Set<String> getArtifactIds(Integer limit) { // TODO Paging and order by

        return artifactRepository.getArtifactIds(limit);
    }

    @Override
    public ArtifactSearchResultsDto searchArtifacts(Set<SearchFilter> filters, OrderBy orderBy,
            OrderDirection orderDirection, int offset, int limit, boolean skipCount) {

        return searchRepository.searchArtifacts(filters, orderBy, orderDirection, offset, limit, skipCount);
    }

    @Override
    public ArtifactMetaDataDto getArtifactMetaData(String groupId, String artifactId)
            throws ArtifactNotFoundException, RegistryStorageException {

        return artifactRepository.getArtifactMetaData(groupId, artifactId);
    }

    @Override
    public List<ArtifactMetaDataDto> getArtifactsMetaData(Collection<GA> artifacts) throws RegistryStorageException {
        return artifactRepository.getArtifactsMetaData(artifacts);
    }

    /**
     * @param references may be null
     */
    @Override
    public ArtifactVersionMetaDataDto getArtifactVersionMetaDataByContent(String groupId, String artifactId,
            boolean canonical, TypedContent content, List<ArtifactReferenceDto> references)
            throws ArtifactNotFoundException, RegistryStorageException {

        return versionRepository.getArtifactVersionMetaDataByContent(groupId, artifactId, canonical, content,
                references);
    }

    @Override
    public void updateArtifactMetaData(String groupId, String artifactId,
            EditableArtifactMetaDataDto metaData) throws ArtifactNotFoundException, RegistryStorageException {

        artifactRepository.updateArtifactMetaData(groupId, artifactId, metaData);
    }

    @Override
    public List<RuleType> getArtifactRules(String groupId, String artifactId)
            throws ArtifactNotFoundException, RegistryStorageException {

        return ruleRepository.getArtifactRules(groupId, artifactId);
    }

    @Override
    public List<RuleType> getGroupRules(String groupId) throws RegistryStorageException {

        return ruleRepository.getGroupRules(groupId);
    }

    @Override
    public void createArtifactRule(String groupId, String artifactId, RuleType rule,
            RuleConfigurationDto config)
            throws ArtifactNotFoundException, RuleAlreadyExistsException, RegistryStorageException {

        ruleRepository.createArtifactRule(groupId, artifactId, rule, config);
    }

    @Override
    public void createGroupRule(String groupId, RuleType rule, RuleConfigurationDto config)
            throws RegistryStorageException {

        ruleRepository.createGroupRule(groupId, rule, config);
    }

    @Override
    public void deleteArtifactRules(String groupId, String artifactId)
            throws ArtifactNotFoundException, RegistryStorageException {

        ruleRepository.deleteArtifactRules(groupId, artifactId);
    }

    @Override
    public void deleteGroupRules(String groupId) throws RegistryStorageException {

        ruleRepository.deleteGroupRules(groupId);
    }

    @Override
    public RuleConfigurationDto getArtifactRule(String groupId, String artifactId, RuleType rule)
            throws ArtifactNotFoundException, RuleNotFoundException, RegistryStorageException {

        return ruleRepository.getArtifactRule(groupId, artifactId, rule);
    }

    @Override
    public RuleConfigurationDto getGroupRule(String groupId, RuleType rule) throws RegistryStorageException {

        return ruleRepository.getGroupRule(groupId, rule);
    }

    @Override
    public void updateArtifactRule(String groupId, String artifactId, RuleType rule,
            RuleConfigurationDto config)
            throws ArtifactNotFoundException, RuleNotFoundException, RegistryStorageException {

        ruleRepository.updateArtifactRule(groupId, artifactId, rule, config);
    }

    @Override
    public void updateGroupRule(String groupId, RuleType rule, RuleConfigurationDto config)
            throws RegistryStorageException {

        ruleRepository.updateGroupRule(groupId, rule, config);
    }

    @Override
    public void deleteArtifactRule(String groupId, String artifactId, RuleType rule)
            throws ArtifactNotFoundException, RuleNotFoundException, RegistryStorageException {

        ruleRepository.deleteArtifactRule(groupId, artifactId, rule);
    }

    @Override
    public void deleteGroupRule(String groupId, RuleType rule) throws RegistryStorageException {

        ruleRepository.deleteGroupRule(groupId, rule);
    }

    @Override
    public ContractRuleSetDto getArtifactContractRuleset(String groupId, String artifactId)
            throws RegistryStorageException {
        return contractRuleRepository.getArtifactContractRuleset(groupId, artifactId);
    }

    @Override
    public void setArtifactContractRuleset(String groupId, String artifactId,
            ContractRuleSetDto ruleset) throws RegistryStorageException {
        // Fired in the same transaction, so the outbox row commits or rolls back with the ruleset.
        handles.withHandleNoException(handle -> {
            contractRuleRepository.setArtifactContractRuleset(groupId, artifactId, ruleset);
            outboxEvent.fire(SqlOutboxEvent.of(ContractRulesetConfigured.of(
                    groupId, artifactId, null, ContractRulesetConfigured.Action.SET)));
            return null;
        });
    }

    @Override
    public void deleteArtifactContractRuleset(String groupId, String artifactId)
            throws RegistryStorageException {
        // Fired in the same transaction, so the outbox row commits or rolls back with the ruleset.
        handles.withHandleNoException(handle -> {
            contractRuleRepository.deleteArtifactContractRuleset(groupId, artifactId);
            outboxEvent.fire(SqlOutboxEvent.of(ContractRulesetConfigured.of(
                    groupId, artifactId, null, ContractRulesetConfigured.Action.DELETE)));
            return null;
        });
    }

    @Override
    public ContractRuleSetDto getVersionContractRuleset(String groupId, String artifactId,
            String version) throws VersionNotFoundException, RegistryStorageException {
        return contractRuleRepository.getVersionContractRuleset(groupId, artifactId, version);
    }

    @Override
    public void setVersionContractRuleset(String groupId, String artifactId, String version,
            ContractRuleSetDto ruleset) throws VersionNotFoundException, RegistryStorageException {
        // Fired in the same transaction, so the outbox row commits or rolls back with the ruleset.
        handles.withHandleNoException(handle -> {
            contractRuleRepository.setVersionContractRuleset(groupId, artifactId, version, ruleset);
            outboxEvent.fire(SqlOutboxEvent.of(ContractRulesetConfigured.of(
                    groupId, artifactId, version, ContractRulesetConfigured.Action.SET)));
            return null;
        });
    }

    @Override
    public void deleteVersionContractRuleset(String groupId, String artifactId, String version)
            throws VersionNotFoundException, RegistryStorageException {
        // Fired in the same transaction, so the outbox row commits or rolls back with the ruleset.
        handles.withHandleNoException(handle -> {
            contractRuleRepository.deleteVersionContractRuleset(groupId, artifactId, version);
            outboxEvent.fire(SqlOutboxEvent.of(ContractRulesetConfigured.of(
                    groupId, artifactId, version, ContractRulesetConfigured.Action.DELETE)));
            return null;
        });
    }

    @Override
    public ContractRuleSetDto getGlobalContractRuleset() throws RegistryStorageException {
        return contractRuleRepository.getGlobalContractRuleset();
    }

    @Override
    public void setGlobalContractRuleset(ContractRuleSetDto ruleset) throws RegistryStorageException {
        // Fired in the same transaction, so the outbox row commits or rolls back with the ruleset.
        handles.withHandleNoException(handle -> {
            contractRuleRepository.setGlobalContractRuleset(ruleset);
            outboxEvent.fire(SqlOutboxEvent
                    .of(ContractRulesetConfigured.ofGlobal(ContractRulesetConfigured.Action.SET)));
            return null;
        });
    }

    @Override
    public void deleteGlobalContractRuleset() throws RegistryStorageException {
        // Fired in the same transaction, so the outbox row commits or rolls back with the ruleset.
        handles.withHandleNoException(handle -> {
            contractRuleRepository.deleteGlobalContractRuleset();
            outboxEvent.fire(SqlOutboxEvent
                    .of(ContractRulesetConfigured.ofGlobal(ContractRulesetConfigured.Action.DELETE)));
            return null;
        });
    }

    @Override
    public void insertContractAuditEntry(ContractAuditEntryDto entry) throws RegistryStorageException {
        contractAuditRepository.insertAuditEntry(entry);
    }

    @Override
    public List<ContractAuditEntryDto> getContractAuditLog(String groupId, String artifactId,
            int offset, int limit) throws RegistryStorageException {
        return contractAuditRepository.getAuditLog(groupId, artifactId, offset, limit);
    }

    @Override
    public List<ContractRuleWithCoordinatesDto> getContractRulesByTag(String tag)
            throws RegistryStorageException {
        return contractRuleRepository.getContractRulesByTag(tag);
    }

    @Override
    public void mergeArtifactLabels(String groupId, String artifactId, String prefix,
            Map<String, String> labels) throws RegistryStorageException {
        mergeArtifactLabelsIfMatch(groupId, artifactId, prefix, labels, Map.of());
    }

    @Override
    public void mergeArtifactLabels(String groupId, String artifactId, String prefix,
            Map<String, String> labels, Map<String, String> expected) throws RegistryStorageException {
        mergeArtifactLabelsIfMatch(groupId, artifactId, prefix, labels, expected);
    }

    @Override
    public void compareAndSetArtifactLabels(String groupId, String artifactId, Map<String, String> expected,
            Map<String, String> labels) throws RegistryStorageException {
        mergeArtifactLabelsIfMatch(groupId, artifactId, null, labels, expected);
    }

    /**
     * Merges labels into an artifact under its row lock: checks that each expected label still has its
     * expected value (a {@code null} value meaning absent), deletes the labels matching the prefix (if
     * any), then sets the given labels.
     */
    private void mergeArtifactLabelsIfMatch(String groupId, String artifactId, String prefix,
            Map<String, String> labels, Map<String, String> expected) throws RegistryStorageException {
        String normalizedGroup = normalizeGroupId(groupId);
        handles.withHandleNoException(handle -> {
            // An UPDATE locks the canonical row on every supported SQL dialect, including SQL Server.
            // Read/merge after acquiring it so concurrent label writers cannot clobber unrelated keys.
            int count = handle.createUpdate("UPDATE artifacts SET modifiedOn = modifiedOn WHERE groupId = ? AND artifactId = ?")
                    .bind(0, normalizedGroup).bind(1, artifactId).execute();
            if (count == 0) {
                throw new ArtifactNotFoundException(groupId, artifactId);
            }
            var existing = artifactRepository.getArtifactMetaData(groupId, artifactId).getLabels();
            Map<String, String> merged = existing == null ? new HashMap<>() : new HashMap<>(existing);
            expected.forEach((key, value) -> {
                if (!Objects.equals(value, merged.get(key))) {
                    throw new ContractStateConflictException(groupId, artifactId);
                }
            });
            if (prefix != null) {
                merged.keySet().removeIf(key -> key.startsWith(prefix));
            }
            merged.putAll(labels);
            artifactRepository.updateArtifactMetaData(groupId, artifactId,
                    EditableArtifactMetaDataDto.builder().labels(merged).build());
            return null;
        });
    }

    @Override
    public void updateContractMetadata(String groupId, String artifactId, String prefix,
            Map<String, String> labels) throws RegistryStorageException {
        // Atomic merge scoped to the contract prefix.
        mergeArtifactLabels(groupId, artifactId, prefix, labels);

        outboxEvent.fire(SqlOutboxEvent.of(ContractMetadataUpdated.of(groupId, artifactId)));
    }

    @Override
    public void updateContractMetadata(String groupId, String artifactId, String prefix,
            Map<String, String> labels, Map<String, String> expected) throws RegistryStorageException {
        mergeArtifactLabelsIfMatch(groupId, artifactId, prefix, labels, expected);

        outboxEvent.fire(SqlOutboxEvent.of(ContractMetadataUpdated.of(groupId, artifactId)));
    }

    @Override
    public void transitionContractStatus(String groupId, String artifactId, String fromStatus,
            String toStatus, String prefix, String effectiveDate) throws RegistryStorageException {
        // A single compare-and-set on the status and lifecycle date labels: the transition was
        // validated against fromStatus, so it only applies if the status has not changed since.
        String statusKey = prefix + ContractLabels.SUFFIX_STATUS;
        Map<String, String> expected = new HashMap<>();
        expected.put(statusKey, fromStatus);
        Map<String, String> labels = new HashMap<>();
        labels.put(statusKey, toStatus);
        if (ContractStatus.STABLE.name().equals(toStatus)) {
            labels.put(prefix + ContractLabels.SUFFIX_STABLE_DATE, effectiveDate);
        }
        if (ContractStatus.DEPRECATED.name().equals(toStatus)) {
            labels.put(prefix + ContractLabels.SUFFIX_DEPRECATED_DATE, effectiveDate);
        }
        mergeArtifactLabelsIfMatch(groupId, artifactId, null, labels, expected);

        outboxEvent.fire(SqlOutboxEvent
                .of(ContractStatusChanged.of(groupId, artifactId, fromStatus, toStatus)));
    }

    @Override
    public void mergeVersionLabels(String groupId, String artifactId, String version,
            String prefix, Map<String, String> labels) throws RegistryStorageException {
        for (String key : labels.keySet()) {
            if (key.length() > SqlVersionRepository.MAX_LABEL_KEY_LENGTH) {
                throw new RegistryStorageException("Label key exceeds maximum length ("
                        + SqlVersionRepository.MAX_LABEL_KEY_LENGTH + "): " + key);
            }
        }
        String normalizedGroup = normalizeGroupId(groupId);
        long globalId = versionRepository.getArtifactVersionMetaData(normalizedGroup, artifactId, version)
                .getGlobalId();
        handles.withHandleNoException(handle -> {
            // Lock the version row first, as mergeArtifactLabels does for the artifact row, so that
            // concurrent label writers cannot clobber unrelated keys. Then merge into the stored
            // labels, which keep the case of their keys (only the search index is lower-cased).
            handle.createUpdate("UPDATE versions SET modifiedOn = modifiedOn WHERE globalId = ?")
                    .bind(0, globalId).execute();
            var existing = versionRepository.getArtifactVersionMetaData(normalizedGroup, artifactId, version)
                    .getLabels();
            Map<String, String> merged = existing == null ? new HashMap<>() : new HashMap<>(existing);
            merged.keySet().removeIf(key -> key.startsWith(prefix));
            merged.putAll(labels);
            versionRepository.updateArtifactVersionMetaData(groupId, artifactId, version,
                    EditableVersionMetaDataDto.builder().labels(merged).build());
            return null;
        });
    }

    @Override
    public List<String> getArtifactVersions(String groupId, String artifactId)
            throws ArtifactNotFoundException, RegistryStorageException {

        return getArtifactVersions(groupId, artifactId,
                storageBehaviorProps.getDefaultArtifactRetrievalBehavior());
    }

    @Override
    public List<String> getArtifactVersions(String groupId, String artifactId, Set<VersionState> filterBy)
            throws ArtifactNotFoundException, RegistryStorageException {

        return versionRepository.getArtifactVersions(groupId, artifactId, filterBy);
    }

    @Override
    public VersionSearchResultsDto searchVersions(Set<SearchFilter> filters, OrderBy orderBy,
            OrderDirection orderDirection, int offset, int limit, boolean skipCount)
            throws RegistryStorageException {

        return searchRepository.searchVersions(filters, orderBy, orderDirection, offset, limit, skipCount);
    }

    @Override
    public StoredArtifactVersionDto getArtifactVersionContent(long globalId)
            throws ArtifactNotFoundException, RegistryStorageException {

        return versionRepository.getArtifactVersionContent(globalId);
    }

    @Override
    public StoredArtifactVersionDto getArtifactVersionContent(String groupId, String artifactId,
            String version)
            throws ArtifactNotFoundException, VersionNotFoundException, RegistryStorageException {

        return versionRepository.getArtifactVersionContent(groupId, artifactId, version);
    }

    @Override
    public void updateArtifactVersionContent(String groupId, String artifactId, String version,
            String artifactType, ContentWrapperDto content) throws RegistryStorageException {

        log.debug("Updating content for artifact version: {} {} @ {}", groupId, artifactId, version);

        // Put the new content in the DB and get the unique content ID back.
        long contentId = ensureContentAndGetId(artifactType, content, true);

        // Update the version content and its structured-content index in a single transaction so the
        // index can never be left pointing at a previous version's content.
        handles.withHandleNoException(handle -> {
            lockArtifactForVersionWrite(handle, groupId, artifactId);
            versionRepository.updateArtifactVersionContentRaw(handle, groupId, artifactId, version,
                    contentId);
            // The structured-content index is artifact-scoped and reflects the artifact's latest version.
            // This method can target any DRAFT version, which is not necessarily the latest one (e.g. a
            // DRAFT v1 sitting behind an ENABLED v2), so re-indexing unconditionally would replace the
            // latest version's elements with an older version's and make the latest content unsearchable.
            // The extractor check is first on purpose: it is an in-memory lookup, so the artifact types
            // that never produce structured content (AVRO, PROTOBUF, JSON, ...) - the overwhelming
            // majority of writes - skip the latest-version query entirely, and only agent card, MCP tool
            // and OpenAPI/AsyncAPI writes pay for it.
            refreshStructuredContentRaw(handle, groupId, artifactId);
            return null;
        });
    }

    @Override
    public void deleteArtifactVersion(String groupId, String artifactId, String version)
            throws ArtifactNotFoundException, VersionNotFoundException, RegistryStorageException {

        handles.withHandleNoException(handle -> {
            lockArtifactForVersionWrite(handle, groupId, artifactId);
            versionRepository.deleteArtifactVersion(groupId, artifactId, version);
            refreshStructuredContentRaw(handle, groupId, artifactId);
            return null;
        });
    }

    @Override
    public ArtifactVersionMetaDataDto getArtifactVersionMetaData(Long globalId)
            throws VersionNotFoundException, RegistryStorageException {

        return versionRepository.getArtifactVersionMetaData(globalId);
    }

    @Override
    public VersionWithArtifactMetaDataDto getArtifactVersionWithArtifactMetaData(Long globalId)
            throws VersionNotFoundException, RegistryStorageException {
        return versionRepository.getArtifactVersionWithArtifactMetaData(globalId);
    }

    @Override
    public ArtifactVersionMetaDataDto getArtifactVersionMetaData(String groupId, String artifactId,
            String version) {

        return versionRepository.getArtifactVersionMetaData(groupId, artifactId, version);
    }

    @Override
    public ArtifactVersionMetaDataDto getArtifactVersionMetaDataByVersionOrder(String groupId,
            String artifactId, int versionOrder) {

        return versionRepository.getArtifactVersionMetaDataByVersionOrder(groupId, artifactId, versionOrder);
    }

    @Override
    public List<ArtifactVersionMetaDataDto> getVersionsModifiedSince(long sinceTimestamp) {
        return versionRepository.getVersionsModifiedSince(sinceTimestamp);
    }

    @Override
    public long countVersionsModifiedSince(long sinceTimestamp) {
        return versionRepository.countVersionsModifiedSince(sinceTimestamp);
    }

    @Override
    public long getLatestVersionTimestamp() {
        return versionRepository.getLatestVersionTimestamp();
    }

    @Override
    public List<Long> getAllVersionGlobalIds() {
        return versionRepository.getAllVersionGlobalIds();
    }

    @Override
    public void forEachVersion(Consumer<VersionContentDto> consumer) {
        versionRepository.forEachVersion(consumer);
    }

    @Override
    public void forEachVersion(long sinceTimestamp, Consumer<VersionContentDto> consumer) {
        versionRepository.forEachVersion(sinceTimestamp, consumer);
    }

    @Override
    public void updateArtifactVersionMetaData(String groupId, String artifactId, String version,
            EditableVersionMetaDataDto editableMetadata)
            throws ArtifactNotFoundException, VersionNotFoundException, RegistryStorageException {

        versionRepository.updateArtifactVersionMetaData(groupId, artifactId, version, editableMetadata);
    }

    @Override
    public CommentDto createArtifactVersionComment(String groupId, String artifactId, String version,
            String value) {

        return commentRepository.createArtifactVersionComment(groupId, artifactId, version, value);
    }

    @Override
    public List<CommentDto> getArtifactVersionComments(String groupId, String artifactId, String version) {

        return commentRepository.getArtifactVersionComments(groupId, artifactId, version);
    }

    @Override
    public void deleteArtifactVersionComment(String groupId, String artifactId, String version,
            String commentId) {

        commentRepository.deleteArtifactVersionComment(groupId, artifactId, version, commentId);
    }

    @Override
    public void updateArtifactVersionComment(String groupId, String artifactId, String version,
            String commentId, String value) {

        commentRepository.updateArtifactVersionComment(groupId, artifactId, version, commentId, value);
    }

    @Override
    public VersionState getArtifactVersionState(String groupId, String artifactId, String version) {

        return versionRepository.getArtifactVersionState(groupId, artifactId, version);
    }

    @Override
    public void updateArtifactVersionStates(String groupId, String artifactId, List<String> versions,
            VersionState newState, String labelPrefix, Map<String, String> labels) {
        handles.withHandleNoException(handle -> {
            // Validate every target before changing any of them. Nested repository calls share this
            // handle and transaction, including outbox rows and label indexes.
            for (String version : versions) {
                versionRepository.getArtifactVersionMetaData(groupId, artifactId, version);
            }
            for (String version : versions) {
                updateArtifactVersionState(groupId, artifactId, version, newState, false);
                ArtifactVersionMetaDataDto metadata = versionRepository.getArtifactVersionMetaData(
                        groupId, artifactId, version);
                Map<String, String> merged = new HashMap<>();
                if (metadata.getLabels() != null) {
                    merged.putAll(metadata.getLabels());
                }
                merged.keySet().removeIf(key -> key.startsWith(labelPrefix));
                merged.putAll(labels);
                // Keep the canonical label map intact. Rebuilding it from the search index would
                // truncate/lowercase unrelated publisher metadata.
                versionRepository.updateArtifactVersionMetaData(groupId, artifactId, version,
                        EditableVersionMetaDataDto.builder().labels(merged).build());
            }
            return null;
        });
    }

    @Override
    public void updateArtifactVersionState(String groupId, String artifactId, String version,
            VersionState newState, boolean dryRun) {
        handles.withHandleNoException(handle -> {
            lockArtifactForVersionWrite(handle, groupId, artifactId);
            if (dryRun) {
                handle.setRollback(true);
            }
            VersionState currentState = versionRepository.getArtifactVersionState(groupId, artifactId, version);
            versionRepository.updateArtifactVersionState(groupId, artifactId, version, newState, dryRun);
            // Published drafts need real content hashes; deduplication must not abort this transaction.
            if (!dryRun && currentState == VersionState.DRAFT && newState != VersionState.DRAFT) {
                ArtifactVersionMetaDataDto versionMeta = versionRepository.getArtifactVersionMetaData(groupId,
                        artifactId, version);
                ContentWrapperDto contentDto = contentRepository.getContentById(versionMeta.getContentId());
                if (contentDto.getContentHash() != null && contentDto.getContentHash().startsWith("draft:")) {
                    String artifactType = versionMeta.getArtifactType();
                    long newContentId = ensureContentAndGetId(artifactType, contentDto, false);
                    if (newContentId != versionMeta.getContentId()) {
                        versionRepository.updateArtifactVersionContent(groupId, artifactId, version, newContentId);
                    }
                }
            }
            refreshStructuredContentRaw(handle, groupId, artifactId);
            return null;
        });
    }

    @Override
    public List<RuleType> getGlobalRules() throws RegistryStorageException {

        return ruleRepository.getGlobalRules();
    }

    @Override
    public void createGlobalRule(RuleType rule, RuleConfigurationDto config)
            throws RuleAlreadyExistsException, RegistryStorageException {

        ruleRepository.createGlobalRule(rule, config);
    }

    @Override
    public void deleteGlobalRules() throws RegistryStorageException {

        ruleRepository.deleteGlobalRules();
    }

    @Override
    public RuleConfigurationDto getGlobalRule(RuleType rule)
            throws RuleNotFoundException, RegistryStorageException {

        return ruleRepository.getGlobalRule(rule);
    }

    @Override
    public void updateGlobalRule(RuleType rule, RuleConfigurationDto config)
            throws RuleNotFoundException, RegistryStorageException {

        ruleRepository.updateGlobalRule(rule, config);
    }

    @Override
    public void deleteGlobalRule(RuleType rule) throws RuleNotFoundException, RegistryStorageException {

        ruleRepository.deleteGlobalRule(rule);
    }

    @Override
    public List<DynamicConfigPropertyDto> getConfigProperties() throws RegistryStorageException {

        return configRepository.getConfigProperties();
    }

    @Override
    public DynamicConfigPropertyDto getConfigProperty(String propertyName) throws RegistryStorageException {

        return configRepository.getConfigProperty(propertyName);
    }

    @Override
    public DynamicConfigPropertyDto getRawConfigProperty(String propertyName) {

        return configRepository.getRawConfigProperty(propertyName);
    }

    @Override
    public void setConfigProperty(DynamicConfigPropertyDto propertyDto) throws RegistryStorageException {

        configRepository.setConfigProperty(propertyDto);
    }

    @Override
    public void deleteConfigProperty(String propertyName) throws RegistryStorageException {

        configRepository.deleteConfigProperty(propertyName);
    }

    @Override
    public List<DynamicConfigPropertyDto> getStaleConfigProperties(Instant lastRefresh)
            throws RegistryStorageException {

        return configRepository.getStaleConfigProperties(lastRefresh);
    }

    private void ensureGroup(GroupMetaDataDto group) {
        try {
            createGroup(group);
        } catch (GroupAlreadyExistsException e) {
            // This is OK - we're happy if the group already exists.
        }
    }

    /**
     * @see RegistryStorage#createGroup(io.apicurio.registry.storage.dto.GroupMetaDataDto)
     */
    @Override
    public void createGroup(GroupMetaDataDto group)
            throws GroupAlreadyExistsException, RegistryStorageException {

        groupRepository.createGroup(group);
    }

    /**
     * Deletes a group and all artifacts in that group.
     *
     * @see io.apicurio.registry.storage.RegistryStorage#deleteGroup(java.lang.String)
     */
    @Override
    public void deleteGroup(String groupId) throws GroupNotFoundException, RegistryStorageException {

        groupRepository.deleteGroup(groupId);
    }

    /**
     * @see io.apicurio.registry.storage.RegistryStorage#updateGroupMetaData(java.lang.String,
     *      io.apicurio.registry.storage.dto.EditableGroupMetaDataDto)
     */
    @Override
    public void updateGroupMetaData(String groupId, EditableGroupMetaDataDto dto) {

        groupRepository.updateGroupMetaData(groupId, dto);
    }

    @Override
    public List<String> getGroupIds(Integer limit) throws RegistryStorageException {

        return groupRepository.getGroupIds(limit);
    }

    @Override
    public GroupMetaDataDto getGroupMetaData(String groupId)
            throws GroupNotFoundException, RegistryStorageException {

        return groupRepository.getGroupMetaData(groupId);
    }

    /**
     * Called to export all data in the Registry out to e.g. a .zip file.  Called by the
     * DataExporter class when exporting all Registry data.
     */
    @Override
    public void exportData(String groupId, Function<Entity, Void> handler) throws RegistryStorageException {

        // Export a simple manifest file
        ManifestEntity manifest = new ManifestEntity();
        if (securityIdentity != null && securityIdentity.getPrincipal() != null) {
            manifest.exportedBy = securityIdentity.getPrincipal().getName();
        }
        manifest.systemName = system.getName();
        manifest.systemDescription = system.getDescription();
        manifest.systemVersion = system.getVersion();
        manifest.dbVersion = "" + DB_VERSION;
        handler.apply(manifest);

        if (groupId != null) {
            // Group-scoped export: exclude global rules, filter everything by groupId
            exportRepository.exportContent(groupId, handler);
            exportRepository.exportGroups(groupId, handler);
            exportRepository.exportGroupRules(groupId, handler);
            exportRepository.exportArtifacts(groupId, handler);
            exportRepository.exportArtifactVersions(groupId, handler);
            exportRepository.exportVersionComments(groupId, handler);
            exportRepository.exportBranches(groupId, handler);
            exportRepository.exportArtifactRules(groupId, handler);
            exportRepository.exportContractRules(groupId, handler);
        } else {
            // Full export: all data including global rules
            exportRepository.exportContent(handler);
            exportRepository.exportGroups(handler);
            exportRepository.exportGroupRules(handler);
            exportRepository.exportArtifacts(handler);
            exportRepository.exportArtifactVersions(handler);
            exportRepository.exportVersionComments(handler);
            exportRepository.exportBranches(handler);
            exportRepository.exportArtifactRules(handler);
            exportRepository.exportContractRules(handler);
            exportRepository.exportGlobalRules(handler);
        }
    }

    @Override
    public void importData(EntityInputStream entities, boolean preserveGlobalId, boolean preserveContentId) {

        DataImporter dataImporter = new SqlDataImporter(log, utils, this, preserveGlobalId,
                preserveContentId);
        dataImporter.importData(entities, () -> {
        });
    }

    @Override
    public void upgradeData(EntityInputStream entities, boolean preserveGlobalId, boolean preserveContentId) {

        DataImporter dataImporter = new SqlDataUpgrader(log, utils, this, preserveGlobalId,
                preserveContentId);
        dataImporter.importData(entities, () -> {
        });
    }

    @Override
    public long countArtifacts() throws RegistryStorageException {

        return artifactRepository.countArtifacts();
    }

    @Override
    public long countArtifactVersions(String groupId, String artifactId) throws RegistryStorageException {

        return versionRepository.countArtifactVersions(groupId, artifactId);
    }

    private long countArtifactVersionsRaw(Handle handle, String groupId, String artifactId)
            throws RegistryStorageException {
        return versionRepository.countArtifactVersionsRaw(handle, groupId, artifactId);
    }

    @Override
    public long countTotalArtifactVersions() throws RegistryStorageException {

        return versionRepository.countTotalArtifactVersions();
    }

    @Override
    public void createRoleMapping(String principalId, String role, String principalName)
            throws RegistryStorageException {

        roleMappingRepository.createRoleMapping(principalId, role, principalName);
    }

    @Override
    public void deleteRoleMapping(String principalId) throws RegistryStorageException {

        roleMappingRepository.deleteRoleMapping(principalId);
    }

    @Override
    public RoleMappingDto getRoleMapping(String principalId) throws RegistryStorageException {

        return roleMappingRepository.getRoleMapping(principalId);
    }

    @Override
    public String getRoleForPrincipal(String principalId) throws RegistryStorageException {

        return roleMappingRepository.getRoleForPrincipal(principalId);
    }

    @Override
    public List<RoleMappingDto> getRoleMappings() throws RegistryStorageException {

        return roleMappingRepository.getRoleMappings();
    }

    @Override
    public RoleMappingSearchResultsDto searchRoleMappings(int offset, int limit)
            throws RegistryStorageException {

        return roleMappingRepository.searchRoleMappings(offset, limit);
    }

    @Override
    public void updateRoleMapping(String principalId, String role) throws RegistryStorageException {

        roleMappingRepository.updateRoleMapping(principalId, role);
    }

    @Override
    public void createPeer(PeerDto peer) throws RegistryStorageException {

        peerRepository.createPeer(peer);
    }

    @Override
    public PeerDto getPeer(String peerId) throws RegistryStorageException {

        return peerRepository.getPeer(peerId);
    }

    @Override
    public List<PeerDto> getPeers() throws RegistryStorageException {

        return peerRepository.getPeers();
    }

    @Override
    public PeerSearchResultsDto searchPeers(int offset, int limit) throws RegistryStorageException {

        return peerRepository.searchPeers(offset, limit);
    }

    @Override
    public void updatePeer(PeerDto peer) throws RegistryStorageException {

        peerRepository.updatePeer(peer);
    }

    @Override
    public void deletePeer(String peerId) throws RegistryStorageException {

        peerRepository.deletePeer(peerId);
    }

    @Override
    public String createDownload(DownloadContextDto context) throws RegistryStorageException {

        return downloadRepository.createDownload(context);
    }

    @Override
    public DownloadContextDto consumeDownload(String downloadId) throws RegistryStorageException {

        return downloadRepository.consumeDownload(downloadId);
    }

    @Override
    public void deleteAllExpiredDownloads() throws RegistryStorageException {

        downloadRepository.deleteAllExpiredDownloads();
    }

    /**
     * Removes consumed MySQL sequence ticket rows. No-op for other databases or before initialization.
     */
    public void pruneSequenceTickets() {
        if (sequenceRepository != null) {
            sequenceRepository.pruneSequenceTickets();
        }
    }

    @Override
    public void deleteAllOrphanedContent() throws RegistryStorageException {

        handles.withHandleNoException(handle -> {
            contentRepository.deleteAllOrphanedContentRaw(handle);
            return null;
        });
    }

    @Override
    public void deleteAllUserData() {

        cleanupRepository.deleteAllUserData();
    }

    @Override
    public boolean isArtifactExists(String groupId, String artifactId) throws RegistryStorageException {

        return artifactRepository.isArtifactExists(groupId, artifactId);
    }

    @Override
    public boolean isGroupExists(String groupId) throws RegistryStorageException {

        return groupRepository.isGroupExists(groupId);
    }

    @Override
    public List<Long> getContentIdsReferencingArtifactVersion(String groupId, String artifactId,
            String version) {

        return contentRepository.getContentIdsReferencingArtifactVersion(groupId, artifactId, version);
    }

    @Override
    public List<Long> getGlobalIdsReferencingArtifactVersion(String groupId, String artifactId,
            String version) {

        return contentRepository.getGlobalIdsReferencingArtifactVersion(groupId, artifactId, version);
    }

    @Override
    public List<Long> getGlobalIdsReferencingArtifact(String groupId, String artifactId) {

        return contentRepository.getGlobalIdsReferencingArtifact(groupId, artifactId);
    }

    @Override
    public List<ArtifactReferenceDto> getInboundArtifactReferences(String groupId, String artifactId,
            String version) {

        return contentRepository.getInboundArtifactReferences(groupId, artifactId, version);
    }

    @Override
    public boolean isArtifactVersionExists(String groupId, String artifactId, String version)
            throws RegistryStorageException {

        return versionRepository.isArtifactVersionExists(groupId, artifactId, version);
    }

    @Override
    public GroupSearchResultsDto searchGroups(Set<SearchFilter> filters, OrderBy orderBy,
            OrderDirection orderDirection, Integer offset, Integer limit) {

        return groupRepository.searchGroups(filters, orderBy, orderDirection, offset, limit);
    }

    @Override
    public ContentWrapperDto getContentByReference(ArtifactReferenceDto reference) {

        return contentRepository.getContentByReference(reference);
    }

    @Override
    public void resetGlobalId() {

        sequenceRepository.resetGlobalId();
    }

    @Override
    public void resetContentId() {

        sequenceRepository.resetContentId();
    }

    @Override
    public void resetCommentId() {

        sequenceRepository.resetCommentId();
    }

    @Override
    public void importGroupRule(GroupRuleEntity entity) {
        handles.withHandleNoException(handle -> {
            ruleRepository.importGroupRule(entity);
            outboxEvent.fire(SqlOutboxEvent.of(ImportEvents.of(entity)));
            return null;
        });
    }

    @Override
    public void importArtifactRule(ArtifactRuleEntity entity) {
        handles.withHandleNoException(handle -> {
            ruleRepository.importArtifactRule(entity);
            outboxEvent.fire(SqlOutboxEvent.of(ImportEvents.of(entity)));
            return null;
        });
    }

    @Override
    public void importContractRule(ContractRuleEntity entity) {
        handles.withHandleNoException(handle -> {
            contractRuleRepository.importContractRule(entity);
            String version = entity.globalId == null ? null
                    : versionRepository.getArtifactVersionMetaData(entity.globalId).getVersion();
            outboxEvent.fire(SqlOutboxEvent.of(ImportEvents.of(entity, version)));
            return null;
        });
    }

    @Override
    public void importArtifact(ArtifactEntity entity) {
        handles.withHandleNoException(handle -> {
            artifactRepository.importArtifact(entity);
            outboxEvent.fire(SqlOutboxEvent.of(ImportEvents.of(entity)));
            return null;
        });
    }

    @Override
    public void importArtifactVersion(ArtifactVersionEntity entity) {
        handles.withHandleNoException(handle -> {
            lockArtifactForVersionWrite(handle, entity.groupId, entity.artifactId);
            versionRepository.importArtifactVersion(entity);
            refreshStructuredContentRaw(handle, entity.groupId, entity.artifactId);
            outboxEvent.fire(SqlOutboxEvent.of(ImportEvents.of(entity)));
            return null;
        });
    }

    @Override
    public void importContent(ContentEntity entity) {

        contentRepository.importContent(entity);
    }

    @Override
    public void importGlobalRule(GlobalRuleEntity entity) {
        handles.withHandleNoException(handle -> {
            ruleRepository.importGlobalRule(entity);
            outboxEvent.fire(SqlOutboxEvent.of(ImportEvents.of(entity)));
            return null;
        });
    }

    @Override
    public void importGroup(GroupEntity entity) {
        handles.withHandleNoException(handle -> {
            groupRepository.importGroup(entity);
            outboxEvent.fire(SqlOutboxEvent.of(ImportEvents.of(entity)));
            return null;
        });
    }

    @Override
    public void importComment(CommentEntity entity) {

        commentRepository.importCommentRaw(entity);
    }

    @Override
    public boolean isEmpty() {

        return contentRepository.isEmpty();
    }

    @Override
    public long nextContentId() {

        return sequenceRepository.nextContentId();
    }

    @Override
    public long nextGlobalId() {

        return sequenceRepository.nextGlobalId();
    }

    @Override
    public long nextCommentId() {

        return sequenceRepository.nextCommentId();
    }

    @Override
    public boolean isContentExists(String contentHash) throws RegistryStorageException {

        return contentRepository.isContentExists(contentHash);
    }

    @Override
    public boolean isArtifactRuleExists(String groupId, String artifactId, RuleType rule)
            throws RegistryStorageException {

        return ruleRepository.isArtifactRuleExists(groupId, artifactId, rule);
    }

    @Override
    public boolean isGlobalRuleExists(RuleType rule) throws RegistryStorageException {

        return ruleRepository.isGlobalRuleExists(rule);
    }

    @Override
    public boolean isRoleMappingExists(String principalId) {

        return roleMappingRepository.isRoleMappingExists(principalId);
    }

    @Override
    public boolean isPeerExists(String peerId) {

        return peerRepository.isPeerExists(peerId);
    }

    @Override
    public void updateContentCanonicalHash(String newCanonicalHash, long contentId, String contentHash) {

        contentRepository.updateContentCanonicalHash(newCanonicalHash, contentId, contentHash);
    }

    @Override
    public Optional<Long> contentIdFromHash(String contentHash) {

        return contentRepository.contentIdFromHash(contentHash);
    }

    @Override
    public BranchMetaDataDto createBranch(GA ga, BranchId branchId, String description,
            List<String> versions) {

        return handles.withHandleNoException(handle -> {
            lockArtifactForVersionWrite(handle, ga.getRawGroupIdWithNull(), ga.getRawArtifactId());
            var result = branchRepository.createBranch(ga, branchId, description, versions);
            if (BranchId.LATEST.equals(branchId)) {
                refreshStructuredContentRaw(handle, ga.getRawGroupIdWithNull(), ga.getRawArtifactId());
            }
            return result;
        });
    }

    @Override
    public void updateBranchMetaData(GA ga, BranchId branchId, EditableBranchMetaDataDto dto) {

        branchRepository.updateBranchMetaData(ga, branchId, dto);
    }

    @Override
    public BranchSearchResultsDto getBranches(GA ga, int offset, int limit) {

        // Check artifact exists first
        getArtifactMetaData(ga.getRawGroupIdWithNull(), ga.getRawArtifactId());
        return branchRepository.getBranches(ga, offset, limit);
    }

    @Override
    public BranchMetaDataDto getBranchMetaData(GA ga, BranchId branchId) {

        return branchRepository.getBranchMetaData(ga, branchId);
    }

    @Override
    public VersionSearchResultsDto getBranchVersions(GA ga, BranchId branchId, int offset, int limit) {

        return branchRepository.getBranchVersions(ga, branchId, offset, limit);
    }

    @Override
    public void appendVersionToBranch(GA ga, BranchId branchId, VersionId version) {
        handles.withHandleNoException(handle -> {
            lockArtifactForVersionWrite(handle, ga.getRawGroupIdWithNull(), ga.getRawArtifactId());
            branchRepository.appendVersionToBranch(ga, branchId, version);
            if (BranchId.LATEST.equals(branchId)) {
                refreshStructuredContentRaw(handle, ga.getRawGroupIdWithNull(), ga.getRawArtifactId());
            }
            return null;
        });
    }

    @Override
    public void replaceBranchVersions(GA ga, BranchId branchId, List<VersionId> versions) {
        handles.withHandleNoException(handle -> {
            lockArtifactForVersionWrite(handle, ga.getRawGroupIdWithNull(), ga.getRawArtifactId());
            branchRepository.replaceBranchVersions(ga, branchId, versions);
            if (BranchId.LATEST.equals(branchId)) {
                refreshStructuredContentRaw(handle, ga.getRawGroupIdWithNull(), ga.getRawArtifactId());
            }
            return null;
        });
    }

    @Override
    public GAV getBranchTip(GA ga, BranchId branchId, Set<VersionState> filterBy) {

        return branchRepository.getBranchTip(ga, branchId, filterBy);
    }

    @Override
    public void deleteBranch(GA ga, BranchId branchId) {
        handles.withHandleNoException(handle -> {
            lockArtifactForVersionWrite(handle, ga.getRawGroupIdWithNull(), ga.getRawArtifactId());
            branchRepository.deleteBranch(ga, branchId);
            if (BranchId.LATEST.equals(branchId)) {
                refreshStructuredContentRaw(handle, ga.getRawGroupIdWithNull(), ga.getRawArtifactId());
            }
            return null;
        });
    }

    @Override
    public void importBranch(BranchEntity entity) {
        handles.withHandleNoException(handle -> {
            lockArtifactForVersionWrite(handle, entity.groupId, entity.artifactId);
            branchRepository.importBranch(entity);
            refreshStructuredContentRaw(handle, entity.groupId, entity.artifactId);
            return null;
        });
    }

    @Override
    public String triggerSnapshotCreation() throws RegistryStorageException {

        throw new RegistryStorageException(
                "Directly triggering the snapshot creation is not supported for sql storages.");
    }

    @Override
    public String createSnapshot(String location) throws RegistryStorageException {

        return exportRepository.createSnapshot(location);
    }

    @Override
    public String createEvent(OutboxEvent event) {

        return eventRepository.createEvent(event);
    }

    @Override
    public boolean supportsDatabaseEvents() {

        return eventRepository.supportsDatabaseEvents();
    }

    @Override
    public void deleteOldUsageEvents(long cutoffTimestamp) {
        usageRepository.deleteOldUsageEvents(cutoffTimestamp);
    }

    @Override
    public void recordUsageEvent(SchemaUsageEventDto event) {
        usageRepository.recordUsageEvent(event);
    }

    @Override
    public List<SchemaUsageSummaryDto> getArtifactUsageMetrics(String groupId, String artifactId) {
        return usageRepository.getArtifactUsageMetrics(groupId, artifactId);
    }

    @Override
    public UsageSummaryCountsDto getUsageSummaryCounts(long nowMs, long activeMs, long staleMs) {
        return usageRepository.getUsageSummaryCounts(nowMs, activeMs, staleMs);
    }

    @Override
    public List<ConsumerVersionEntryDto> getConsumerVersionHeatmap(String groupId, String artifactId) {
        return usageRepository.getConsumerVersionHeatmap(groupId, artifactId);
    }

    @Override
    public List<DeprecationReadinessDto> getDeprecationReadiness(String groupId, String artifactId,
                                                                  String version) {
        return usageRepository.getDeprecationReadiness(groupId, artifactId, version);
    }

    private boolean isH2() {
        return sqlStatements.dbType().equals("h2");
    }
}
