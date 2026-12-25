package io.apicurio.registry.resolver;

import io.apicurio.registry.resolver.cache.ContentWithReferences;
import io.apicurio.registry.resolver.cache.ERCache;
import io.apicurio.registry.resolver.client.RegistryArtifactReference;
import io.apicurio.registry.resolver.client.RegistryClientFacade;
import io.apicurio.registry.resolver.client.RegistryClientFacadeFactory;
import io.apicurio.registry.resolver.client.RegistryVersionCoordinates;
import io.apicurio.registry.resolver.config.SchemaResolverConfig;
import io.apicurio.registry.resolver.data.Record;
import io.apicurio.registry.resolver.strategy.ArtifactCoordinates;
import io.apicurio.registry.resolver.strategy.ArtifactReference;
import io.apicurio.registry.resolver.strategy.ArtifactReferenceResolverStrategy;
import io.apicurio.registry.resolver.strategy.DefaultReferenceNamingStrategy;
import io.apicurio.registry.resolver.strategy.ReferenceCoordinates;
import io.apicurio.registry.resolver.strategy.ReferenceNamingContext;
import io.apicurio.registry.resolver.strategy.ReferenceNamingStrategy;
import io.apicurio.registry.resolver.utils.Utils;
import io.apicurio.registry.utils.IoUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Base implementation of {@link SchemaResolver}
 */
public abstract class AbstractSchemaResolver<S, T> implements SchemaResolver<S, T> {

    protected final ERCache<SchemaLookupResult<S>> schemaCache = new ERCache<>();
    protected final ConcurrentHashMap<ArtifactCoordinates, ParsedSchema<S>> referenceCache = new ConcurrentHashMap<>();

    protected SchemaResolverConfig config;
    protected SchemaParser<S, T> schemaParser;
    protected RegistryClientFacade clientFacade;
    protected ArtifactReferenceResolverStrategy<S, T> artifactResolverStrategy;
    protected ReferenceNamingStrategy referenceNamingStrategy = new DefaultReferenceNamingStrategy();

    protected String explicitArtifactGroupId;
    protected String explicitArtifactId;
    protected String explicitArtifactVersion;

    /**
     * @deprecated the resolver no longer reads this field; it uses {@link #serializerDereference} and
     *             {@link #deserializerDereference}. It only exposes the global
     *             {@code apicurio.registry.dereference-schema} value to subclasses, and changing it has no effect.
     */
    @Deprecated
    protected boolean resolveDereferenced;

    /** Whether serializer paths dereference (Avro registration, lookups from {@code resolveSchema}). */
    protected boolean serializerDereference;

    /** Whether deserializer paths fetch schemas dereferenced. */
    protected boolean deserializerDereference;

    /**
     * Whether content-ID and content-hash lookups may fetch schemas dereferenced: only when
     * {@code apicurio.registry.deserializer.dereference-schema} is set explicitly.
     */
    protected boolean contentLookupDereferenceOptIn;

    @Override
    public void configure(Map<String, ?> configs, SchemaParser<S, T> schemaParser) {
        this.schemaParser = schemaParser;

        this.config = new SchemaResolverConfig(configs);
        if (clientFacade == null) {
            clientFacade = RegistryClientFacadeFactory.create(config);
        }

        Object ais = config.getArtifactResolverStrategy();
        Utils.instantiate(ArtifactReferenceResolverStrategy.class, ais, this::setArtifactResolverStrategy);
        Utils.instantiate(ReferenceNamingStrategy.class, config.getReferenceNamingStrategy(),
                this::setReferenceNamingStrategy);

        schemaCache.configureLifetime(config.getCheckPeriod());
        schemaCache.configureRetryBackoff(config.getRetryBackoff());
        schemaCache.configureRetryCount(config.getRetryCount());
        schemaCache.configureRetryTransientErrors(config.getRetryTransientErrors());
        schemaCache.configureRetryTotalTimeout(config.getRetryTotalTimeout());
        schemaCache.warnIfRetryBudgetUnbounded(estimateClientRetryLadderSleepMs(config));
        schemaCache.configureCacheLatest(config.getCacheLatest());
        schemaCache.configureFaultTolerantRefresh(config.getFaultTolerantRefresh());
        schemaCache.configureBackgroundRefresh(config.getBackgroundRefresh());
        schemaCache.configureBackgroundRefreshExecutorThreads(config.getBackgroundRefreshExecutorThreads());
        schemaCache.configureBackgroundRefreshTimeout(config.getBackgroundRefreshTimeout());

        schemaCache.configureGlobalIdKeyExtractor(schema -> {
            long globalId = schema.getGlobalId();
            return globalId == 0 ? null : globalId;
        });
        schemaCache.configureContentKeyExtractor(schema -> {
            var rawSchema = schema.getParsedSchema().getRawSchema();
            // Results read by content hash alone carry no global ID or content ID; a serializer reusing them
            // through the content index would write an ID of 0, so they are not indexed by content.
            if (rawSchema != null && (schema.getGlobalId() != 0 || schema.getContentId() != 0)) {
                return ContentWithReferences.builder()
                        .content(IoUtil.toString(rawSchema))
                        .references(schema.getReferences())
                        .build();
            }
            return null;
        });
        schemaCache.configureContentIdKeyExtractor(schema -> {
            long contentId = schema.getContentId();
            return contentId == 0 ? null : contentId;
        });
        schemaCache.configureContentHashKeyExtractor(SchemaLookupResult::getContentHash);
        schemaCache.configureArtifactCoordinatesKeyExtractor(SchemaLookupResult::toArtifactCoordinates);
        schemaCache.checkInitialized();

        String groupIdOverride = config.getExplicitArtifactGroupId();
        if (groupIdOverride != null) {
            this.explicitArtifactGroupId = groupIdOverride;
        }
        String artifactIdOverride = config.getExplicitArtifactId();
        if (artifactIdOverride != null) {
            this.explicitArtifactId = artifactIdOverride;
        }
        String artifactVersionOverride = config.getExplicitArtifactVersion();
        if (artifactVersionOverride != null) {
            this.explicitArtifactVersion = artifactVersionOverride;
        }

        this.resolveDereferenced = config.resolveDereferenced();
        this.serializerDereference = config.serializerDereference();
        this.deserializerDereference = config.deserializerDereference();
        this.contentLookupDereferenceOptIn = config.isDeserializerDereferenceSet();
    }

    @Override
    public void setClientFacade(RegistryClientFacade clientFacade) {
        this.clientFacade = clientFacade;
    }

    @Override
    public RegistryClientFacade getClientFacade() {
        return this.clientFacade;
    }

    /**
     * @param artifactResolverStrategy the artifactResolverStrategy to set
     */
    @Override
    public void setArtifactResolverStrategy(
            ArtifactReferenceResolverStrategy<S, T> artifactResolverStrategy) {
        this.artifactResolverStrategy = artifactResolverStrategy;
    }

    /**
     * @see io.apicurio.registry.resolver.SchemaResolver#getSchemaParser()
     */
    @Override
    public SchemaParser<S, T> getSchemaParser() {
        return this.schemaParser;
    }

    /**
     * Resolve an artifact reference for the given record, and optional parsed schema. This will use the
     * artifact resolver strategy and then override the values from that strategy with any explicitly
     * configured values (groupId, artifactId, version).
     *
     * @param data
     * @param parsedSchema
     * @param isReference
     * @return artifact reference
     */
    protected ArtifactReference resolveArtifactReference(Record<T> data, ParsedSchema<S> parsedSchema,
                                                         boolean isReference, String referenceArtifactId) {
        ArtifactReference artifactReference = artifactResolverStrategy.artifactReference(data, parsedSchema);
        artifactReference = ArtifactReference.builder()
                .groupId(this.explicitArtifactGroupId == null ? artifactReference.getGroupId()
                        : this.explicitArtifactGroupId)
                .artifactId(resolveArtifactId(artifactReference.getArtifactId(), isReference,
                        referenceArtifactId))
                .version(this.explicitArtifactVersion == null ? artifactReference.getVersion()
                        : this.explicitArtifactVersion)
                .build();

        return artifactReference;
    }

    @Override
    public ArtifactReference resolveArtifactReference(Record<T> data, ParsedSchema<S> parsedSchema) {
        if (artifactResolverStrategy == null) {
            return null;
        }
        return resolveArtifactReference(data, parsedSchema, false, null);
    }

    protected String resolveArtifactId(String artifactId, boolean isReference, String referenceArtifactId) {
        if (isReference) {
            return referenceArtifactId;
        } else {
            return this.explicitArtifactId == null ? artifactId : this.explicitArtifactId;
        }
    }

    /**
     * @param referenceNamingStrategy the strategy naming auto-registered referenced schemas
     */
    public void setReferenceNamingStrategy(ReferenceNamingStrategy referenceNamingStrategy) {
        this.referenceNamingStrategy = referenceNamingStrategy;
    }

    /**
     * Coordinates for a referenced schema: the coordinates the resolver would use without a naming strategy,
     * with the group and artifact ID replaced by the reference naming strategy's choice. The version is not
     * affected.
     *
     * @param data the record being serialized
     * @param referencedSchema a schema referenced by the schema being registered
     * @return the coordinates to register the referenced schema under
     * @throws IllegalStateException if the strategy returns no artifact ID
     */
    protected ArtifactReference resolveReferenceArtifactReference(Record<T> data,
            ParsedSchema<S> referencedSchema) {
        String referenceName = referencedSchema.referenceName();
        ArtifactReference defaults = resolveArtifactReference(data, referencedSchema, true, referenceName);
        ReferenceNamingContext context = new ReferenceNamingContext(referenceName, schemaParser.artifactType(),
                defaults.getGroupId(), schemaParser.referenceNamespace(referencedSchema), referencedSchema);
        ReferenceCoordinates coordinates = referenceNamingStrategy.name(context);
        if (coordinates == null || coordinates.artifactId() == null || coordinates.artifactId().isBlank()) {
            throw new IllegalStateException("Reference naming strategy " + referenceNamingStrategy.getClass()
                    .getName() + " returned no artifact ID for reference '" + referenceName + "'.");
        }
        String groupId = coordinates.groupId() == null || coordinates.groupId().isBlank() ? null
                : coordinates.groupId();
        return ArtifactReference.builder().groupId(groupId).artifactId(coordinates.artifactId())
                .version(defaults.getVersion()).build();
    }

    /**
     * Resolves a schema by global ID, using the deserializer dereference setting.
     *
     * @param globalId the global ID
     * @return the schema
     */
    protected SchemaLookupResult<S> resolveSchemaByGlobalId(long globalId) {
        return resolveSchemaByGlobalId(globalId, deserializerDereference);
    }

    /**
     * Resolves a schema by global ID.
     *
     * @param globalId the global ID
     * @param dereference whether to fetch the schema dereferenced
     * @return the schema
     */
    protected SchemaLookupResult<S> resolveSchemaByGlobalId(long globalId, boolean dereference) {
        return schemaCache.getByGlobalId(globalId, globalIdKey -> {
            if (dereference) {
                return resolveSchemaDereferenced(globalIdKey);
            } else {
                return resolveSchemaWithReferences(globalIdKey);
            }
        });
    }

    private SchemaLookupResult<S> resolveSchemaDereferenced(long globalId) {
        // Read as bytes: a dereferenced Protobuf schema is a binary descriptor
        byte[] schema = this.clientFacade.getSchemaBytesByGlobalId(globalId, true);
        S parsed = schemaParser.parseSchema(schema, Collections.emptyMap());

        ParsedSchemaImpl<S> ps = new ParsedSchemaImpl<S>().setParsedSchema(parsed).setRawSchema(schema);

        SchemaLookupResult.SchemaLookupResultBuilder<S> result = SchemaLookupResult.builder();

        return result.globalId(globalId).parsedSchema(ps).build();
    }

    private SchemaLookupResult<S> resolveSchemaWithReferences(long globalId) {
        String rawSchema = this.clientFacade.getSchemaByGlobalId(globalId, false);

        // Get the artifact references
        final List<RegistryArtifactReference> artifactReferences = this.clientFacade.getReferencesByGlobalId(globalId);
        // If there are any references for the schema being parsed, resolve them before parsing the schema
        final Map<String, ParsedSchema<S>> resolvedReferences = resolveReferences(artifactReferences);

        byte[] schema = rawSchema.getBytes(StandardCharsets.UTF_8);
        S parsed = schemaParser.parseSchema(schema, resolvedReferences);

        ParsedSchemaImpl<S> ps = new ParsedSchemaImpl<S>().setParsedSchema(parsed)
                .setSchemaReferences(new ArrayList<>(resolvedReferences.values())).setRawSchema(schema);

        SchemaLookupResult.SchemaLookupResultBuilder<S> result = SchemaLookupResult.builder();

        return result.globalId(globalId).parsedSchema(ps).build();
    }

    /**
     * Resolves artifact references recursively, using an instance-level deduplication cache
     * to avoid redundant Registry API calls for the same groupId/artifactId/version across
     * independent resolution trees.
     *
     * @param artifactReferences the references to resolve
     * @return map of reference name to parsed schema
     */
    protected Map<String, ParsedSchema<S>> resolveReferences(List<RegistryArtifactReference> artifactReferences) {
        Map<String, ParsedSchema<S>> resolvedReferences = new HashMap<>();

        artifactReferences.forEach(reference -> {
            String groupId = reference.getGroupId() == null ? "default" : reference.getGroupId();
            String artifactId = reference.getArtifactId();
            String version = reference.getVersion();

            ArtifactCoordinates coords = ArtifactCoordinates.builder()
                    .groupId(groupId).artifactId(artifactId).version(version).build();

            // Check the instance-level deduplication cache first
            ParsedSchema<S> cached = referenceCache.get(coords);
            if (cached != null) {
                resolvedReferences.put(reference.getName(), cached);
                if (cached.hasReferences()) {
                    for (ParsedSchema<S> nestedRef : cached.getSchemaReferences()) {
                        resolvedReferences.put(nestedRef.referenceName(), nestedRef);
                    }
                }
                return;
            }

            final String referenceContent = this.clientFacade.getSchemaByGAV(groupId, artifactId, version);
            final List<RegistryArtifactReference> referenceReferences =
                    this.clientFacade.getReferencesByGAV(groupId, artifactId, version);

            ParsedSchema<S> parsedRef;
            if (!referenceReferences.isEmpty()) {
                final Map<String, ParsedSchema<S>> nestedReferences =
                        resolveReferences(referenceReferences);
                resolvedReferences.putAll(nestedReferences);
                parsedRef = parseSchemaFromStream(reference.getName(), referenceContent, nestedReferences);
            } else {
                parsedRef = parseSchemaFromStream(reference.getName(), referenceContent, Collections.emptyMap());
            }

            resolvedReferences.put(reference.getName(), parsedRef);
            referenceCache.put(coords, parsedRef);
        });
        return resolvedReferences;
    }

    private ParsedSchema<S> parseSchemaFromStream(String name, String rawSchema,
                                                  Map<String, ParsedSchema<S>> resolvedReferences) {
        byte[] schema = rawSchema.getBytes(StandardCharsets.UTF_8);
        S parsed = schemaParser.parseSchema(schema, resolvedReferences);
        return new ParsedSchemaImpl<S>().setParsedSchema(parsed)
                .setSchemaReferences(new ArrayList<>(resolvedReferences.values())).setReferenceName(name)
                .setRawSchema(schema);
    }

    /**
     * @see io.apicurio.registry.resolver.SchemaResolver#reset()
     */
    @Override
    public void reset() {
        this.schemaCache.clear();
        this.referenceCache.clear();
    }

    /**
     * @see java.io.Closeable#close()
     */
    @Override
    public void close() throws IOException {
    }

    protected SchemaLookupResult<S> loadFromVersionCoordinates(RegistryVersionCoordinates version, ParsedSchema<S> parsedSchema) {
        return loadFromVersionCoordinates(version, parsedSchema, new HashSet<>());
    }

    protected SchemaLookupResult<S> loadFromVersionCoordinates(RegistryVersionCoordinates version, ParsedSchema<S> parsedSchema,
                                                                Set<ArtifactReference> references) {
        return SchemaLookupResult.<S>builder()
                .globalId(version.getGlobalId())
                .contentId(version.getContentId())
                .groupId(version.getGroupId())
                .artifactId(version.getArtifactId())
                .version(String.valueOf(version.getVersion()))
                .parsedSchema(parsedSchema)
                .references(references)
                .build();
    }

    /**
     * Lower-bound estimate of sleep time for one HTTP client retry ladder (excludes request latency).
     * Closed form once the per-step delay hits {@code maxDelayMs}, so a large
     * {@code max-attempts} cannot hang {@code configure()}.
     */
    static long estimateClientRetryLadderSleepMs(SchemaResolverConfig config) {
        if (!config.getClientRetryEnabled()) {
            return 0L;
        }
        long maxAttempts = config.getClientRetryMaxAttempts();
        if (maxAttempts <= 1) {
            return 0L;
        }
        long delayMs = config.getClientRetryDelayMs();
        long maxDelayMs = config.getClientRetryMaxDelayMs();
        if (delayMs <= 0L || maxDelayMs <= 0L) {
            return 0L;
        }
        double multiplier = config.getClientRetryBackoffMultiplier();
        long sleeps = maxAttempts - 1;
        long sleepMs = 0L;
        long step = delayMs;
        for (long i = 0; i < sleeps; i++) {
            long capped = Math.min(step, maxDelayMs);
            sleepMs = saturatingAdd(sleepMs, capped);
            if (capped >= maxDelayMs) {
                long remaining = sleeps - i - 1;
                if (remaining > 0) {
                    sleepMs = saturatingAdd(sleepMs, saturatingMul(remaining, maxDelayMs));
                }
                break;
            }
            double next = step * multiplier;
            if (!Double.isFinite(next) || next >= maxDelayMs) {
                step = maxDelayMs;
            } else {
                step = Math.max(1L, (long) next);
            }
        }
        return sleepMs;
    }

    private static long saturatingAdd(long a, long b) {
        long r = a + b;
        if (((a ^ r) & (b ^ r)) < 0) {
            return Long.MAX_VALUE;
        }
        return r;
    }

    private static long saturatingMul(long a, long b) {
        if (a == 0L || b == 0L) {
            return 0L;
        }
        if (a > Long.MAX_VALUE / b) {
            return Long.MAX_VALUE;
        }
        return a * b;
    }
}
