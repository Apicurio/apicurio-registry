package io.apicurio.registry.storage.impl.polling;

import io.apicurio.registry.storage.RegistryStorage;

import java.time.Duration;
import java.util.List;

/**
 * Configuration interface shared by all polling-based storage implementations.
 * Each implementation (GitOps, KubernetesOps, etc.) provides its own config properties
 * that map to this interface.
 */
public interface PollingStorageConfig {

    /**
     * Returns the name of this storage implementation (e.g., "gitops", "kubernetesops").
     */
    String getStorageName();

    /**
     * Returns the registry ID used to filter data belonging to this instance.
     */
    String getRegistryId();

    /**
     * Returns whether deterministic ID generation is enabled.
     * When enabled, contentId and globalId are derived from content/coordinate hashes
     * if not explicitly specified. When disabled, missing IDs cause an error.
     */
    boolean isDeterministicIdGenerationEnabled();

    Duration getPollPeriod();

    /**
     * Returns how long a storage may go without a successful poll of its sync source before it
     * should be treated as stale rather than ready. A sync source that has stopped responding to
     * polls at all (for example a sidecar container that died, or an unreachable Git remote)
     * otherwise leaves {@code isReady()} latched {@code true} forever after the first successful
     * load, with no way for a Kubernetes readiness probe to detect it.
     */
    Duration getStaleAfter();

    /**
     * Returns whether {@link RegistryStorage#isReady()} reflects staleness at all. When
     * {@code false}, readiness depends only on whether the initial load has completed, as before
     * {@code getStaleAfter()} existed -- the registry keeps reporting ready and keeps serving
     * the last successfully loaded data no matter how long ago it synced, the same way it always
     * behaved before this check was added, and the same way other storage kinds with no sync
     * source behave once initialized. Disable this if you'd rather a Kubernetes readiness probe
     * never stop routing traffic here over a stale sync source, trusting that stale data is
     * still better than no data for your use case.
     */
    boolean isStaleReadinessEnabled();

    /**
     * Returns the debounce quiet period. After detecting a change, the system waits until
     * no new changes are seen for this duration before loading data.
     * Set to Duration.ZERO to disable debouncing.
     */
    Duration getDebounceQuietPeriod();

    /**
     * Returns the debounce max wait time. If changes keep arriving, loading is forced
     * after this duration. Set to Duration.ZERO for no maximum.
     */
    Duration getDebounceMaxWaitPeriod();

    /**
     * Returns whether a registry configuration file matching the registry ID is required.
     * When true, loads are rejected if no matching registry config is found,
     * protecting against accidental data loss.
     */
    boolean isRequireRegistryConfig();

    /**
     * Returns the list of file suffixes that identify registry metadata files.
     * Each suffix is combined with supported extensions (.yaml, .yml, .json) to form
     * the full pattern. For example, suffix "registry" matches "*.registry.yaml",
     * "*.registry.yml", and "*.registry.json".
     */
    List<String> getFileSuffixes();

    /**
     * Returns the label key to use for tagging artifacts with their source ID (e.g., repo ID).
     * Empty string means disabled.
     */
    String getSourceLabelKey();

    /**
     * Checks if a file path matches the registry metadata file convention
     * based on the configured suffixes.
     */
    default boolean isMetadataFile(String path) {
        if (path == null) {
            return false;
        }
        String lowerPath = path.toLowerCase();
        for (String suffix : getFileSuffixes()) {
            String lowerSuffix = "." + suffix.toLowerCase();
            if (lowerPath.endsWith(lowerSuffix + ".yaml")
                    || lowerPath.endsWith(lowerSuffix + ".yml")
                    || lowerPath.endsWith(lowerSuffix + ".json")) {
                return true;
            }
        }
        return false;
    }
}
