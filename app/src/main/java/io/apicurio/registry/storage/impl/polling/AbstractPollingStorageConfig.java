package io.apicurio.registry.storage.impl.polling;

import io.apicurio.common.apps.config.Info;
import lombok.Getter;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static io.apicurio.common.apps.config.ConfigPropertyCategory.CATEGORY_STORAGE;

/**
 * Abstract base class for polling-based storage configuration.
 * Provides shared configuration properties under the {@code apicurio.polling-storage.*} prefix
 * that are common to all polling storage implementations (GitOps, KubernetesOps, etc.).
 */
public abstract class AbstractPollingStorageConfig implements PollingStorageConfig {

    @ConfigProperty(name = "apicurio.polling-storage.id", defaultValue = "main")
    @Info(category = CATEGORY_STORAGE, experimental = true, description = """
            Identifier of this Registry instance. \
            Only data that references this identifier will be loaded.""", availableSince = "3.2.0")
    @Getter
    String registryId;

    @ConfigProperty(name = "apicurio.polling-storage.deterministic-ids-enabled", defaultValue = "true")
    @Info(category = CATEGORY_STORAGE, experimental = true, description = """
            When enabled, contentId and globalId are deterministically generated \
            from content hashes and artifact coordinates if not explicitly specified. \
            When disabled, missing IDs cause an error. \
            Generated IDs use the upper half of positive longs (above Long.MAX_VALUE/2), \
            leaving the lower half for user-specified IDs. \
            Serializers embed these IDs into every message they produce, so an unintended change \
            to how they're generated breaks every message already produced with the old ones; \
            see "Pinning deterministic content and global IDs" in the GitOps storage guide for \
            when and how to pin them explicitly.""",
            availableSince = "3.2.0")
    @Getter
    boolean deterministicIdGenerationEnabled;

    @ConfigProperty(name = "apicurio.polling-storage.poll-period", defaultValue = "PT10S")
    @Info(category = CATEGORY_STORAGE, experimental = true, description = """
            Minimum period between data source polls. \
            The actual poll (reading from Git or Kubernetes) only happens \
            when at least this much time has passed since the last poll.""", availableSince = "3.2.0")
    @Getter
    Duration pollPeriod;

    @ConfigProperty(name = "apicurio.polling-storage.debounce.quiet-period", defaultValue = "PT3S")
    @Info(category = CATEGORY_STORAGE, experimental = true, description = """
            After detecting a change, wait until no new changes are seen for this duration \
            before loading data. Absorbs rapid successive pushes. \
            Set to PT0S to disable debouncing.""", availableSince = "3.2.0")
    @Getter
    Duration debounceQuietPeriod;

    @ConfigProperty(name = "apicurio.polling-storage.debounce.max-wait-period", defaultValue = "PT90S")
    @Info(category = CATEGORY_STORAGE, experimental = true, description = """
            Maximum time to wait for changes to settle before forcing a load. \
            Prevents indefinite delay when changes keep arriving. \
            Set to PT0S for no maximum.""", availableSince = "3.2.0")
    @Getter
    Duration debounceMaxWaitPeriod;

    @ConfigProperty(name = "apicurio.polling-storage.stale-after-duration")
    @Info(category = CATEGORY_STORAGE, experimental = true, description = """
            How long this storage may go without a successful poll of the sync source before \
            it reports not ready, so a Kubernetes readiness probe notices a sync source that \
            has stopped working (for example a dead sidecar container) instead of silently \
            serving stale data forever. Defaults to 3 times the sum of the poll period and the \
            debounce max-wait period, which scales automatically if you change those; set this \
            explicitly to override the computed default.""",
            availableSince = "3.4.0")
    Optional<Duration> staleAfterDuration;

    /**
     * Not {@code @Getter}: unlike the other properties here, this one has a computed default
     * (see the field's {@code @Info} description) rather than a fixed one expressible in
     * {@code @ConfigProperty}'s {@code defaultValue}, since it depends on other properties in
     * this same class.
     */
    @Override
    public Duration getStaleAfter() {
        return staleAfterDuration.orElseGet(() -> getPollPeriod().plus(getDebounceMaxWaitPeriod()).multipliedBy(3));
    }

    @ConfigProperty(name = "apicurio.polling-storage.stale-readiness-enabled", defaultValue = "true")
    @Info(category = CATEGORY_STORAGE, experimental = true, description = """
            Whether a stale sync source (see apicurio.polling-storage.stale-after-duration) makes \
            this storage report not ready. When disabled, readiness depends only on whether the \
            initial load has completed, and the registry keeps serving its last successfully \
            loaded data indefinitely, the same as it did before this check existed in 3.4. \
            Disable this if you'd rather a readiness probe never stop routing traffic here \
            over a stale sync source.""", availableSince = "3.4.0")
    @Getter
    boolean staleReadinessEnabled;

    @ConfigProperty(name = "apicurio.polling-storage.file-suffixes", defaultValue = "registry,ar")
    @Info(category = CATEGORY_STORAGE, experimental = true, description = """
            Comma-separated list of file suffixes that identify registry metadata files. \
            Each suffix is combined with supported extensions (.yaml, .yml, .json) to form \
            the full pattern. For example, suffix "registry" matches *.registry.yaml, \
            *.registry.yml, and *.registry.json.""", availableSince = "3.2.0")
    @Getter
    List<String> fileSuffixes;

    @ConfigProperty(name = "apicurio.polling-storage.require-registry-config", defaultValue = "true")
    @Info(category = CATEGORY_STORAGE, experimental = true, description = """
            When enabled, a load is rejected -- leaving the last successfully loaded data in place -- \
            if the data source does not contain a registry configuration file matching the configured \
            registry ID. This prevents accidental data loss from force-pushes, a wrong branch, or any \
            other situation where the registry file unexpectedly goes missing. It does not need to be \
            disabled to intentionally clear all data: push a commit with only the registry configuration \
            file (no artifacts) and the clear succeeds with this still enabled, since the file is still \
            present. Disable this only temporarily, for a new registry instance whose data source does \
            not have a registry configuration file yet (for example, infrastructure provisioned before \
            the first commit), so it reports ready instead of failing every load while waiting for one. \
            Re-enable it once that file exists, so this still protects against the registry file being \
            unexpectedly lost later.""", availableSince = "3.2.0")
    @Getter
    boolean requireRegistryConfig;

    @ConfigProperty(name = "apicurio.polling-storage.source-label-key", defaultValue = "system:source")
    @Info(category = CATEGORY_STORAGE, experimental = true, description = """
            Label key used to tag imported artifacts and groups with their source ID \
            (e.g., repository ID). Set to empty string to disable.""", availableSince = "3.2.0")
    @Getter
    String sourceLabelKey;
}
