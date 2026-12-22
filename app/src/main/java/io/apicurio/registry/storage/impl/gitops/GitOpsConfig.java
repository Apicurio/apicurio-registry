package io.apicurio.registry.storage.impl.gitops;

import io.apicurio.common.apps.config.Info;
import io.apicurio.registry.exception.ConfigurationException;
import io.apicurio.registry.storage.impl.polling.AbstractPollingStorageConfig;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import lombok.Getter;
import org.eclipse.microprofile.config.ConfigProvider;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static io.apicurio.common.apps.config.ConfigPropertyCategory.CATEGORY_GITOPS;

@ApplicationScoped
public class GitOpsConfig extends AbstractPollingStorageConfig {

    @ConfigProperty(name = "apicurio.gitops.workspace", defaultValue = "/repos")
    @Info(category = CATEGORY_GITOPS, description = """
            Base directory where Git repositories are mounted. \
            Repository directories are resolved relative to this path.""", availableSince = "3.2.0")
    @Getter
    String workspace;

    // Single-repo shorthand properties (used when apicurio.gitops.repos.N.* is not configured).
    // Optional so we can detect when the user explicitly sets them (vs using defaults).
    @ConfigProperty(name = "apicurio.gitops.repo.dir")
    @Info(category = CATEGORY_GITOPS, description = """
            Directory name of the Git repository, relative to the workspace. \
            This is a shorthand for single-repo setups. For multiple repositories, \
            use the indexed apicurio.gitops.repos.N.dir properties instead.""", availableSince = "3.2.0")
    Optional<String> repoDir;

    @ConfigProperty(name = "apicurio.gitops.repo.branch")
    @Info(category = CATEGORY_GITOPS, description = """
            Branch to read from. \
            This is a shorthand for single-repo setups. For multiple repositories, \
            use the indexed apicurio.gitops.repos.N.branch properties instead.""", availableSince = "3.2.0")
    Optional<String> repoBranch;

    @ConfigProperty(name = "apicurio.gitops.repo.tag")
    @Info(category = CATEGORY_GITOPS, description = """
            Tag to pin in the repository. Mutually exclusive with branch and commit. \
            This is a shorthand for single-repo setups. For multiple repositories, \
            use the indexed apicurio.gitops.repos.N.tag properties instead.""", availableSince = "3.5.0")
    Optional<String> repoTag;

    @ConfigProperty(name = "apicurio.gitops.repo.commit")
    @Info(category = CATEGORY_GITOPS, description = """
            Exact commit SHA (40-character hex) to pin in the repository. Mutually exclusive with branch and tag. \
            This is a shorthand for single-repo setups. For multiple repositories, \
            use the indexed apicurio.gitops.repos.N.commit properties instead.""", availableSince = "3.5.0")
    Optional<String> repoCommit;

    @ConfigProperty(name = "apicurio.gitops.validate.enabled", defaultValue = "true")
    @Info(category = CATEGORY_GITOPS, description = """
            Enable the dry-run validation endpoints and the sidecar validation watch loop. \
            When disabled, validation endpoints return HTTP 503.""", availableSince = "3.3.0")
    @Getter
    boolean validateEnabled;

    @ConfigProperty(name = "apicurio.gitops.validate.task.ttl.seconds", defaultValue = "3600")
    @Info(category = CATEGORY_GITOPS, description = """
            Time-to-live for dry-run validation tasks in seconds. \
            Tasks are automatically removed after this period.""", availableSince = "3.3.0")
    @Getter
    int validateTaskTtlSeconds;

    @ConfigProperty(name = "apicurio.gitops.validate.max-tasks", defaultValue = "5")
    @Info(category = CATEGORY_GITOPS, description = """
            Maximum number of validation tasks with disk resources (submitted, fetching, \
            validating, or awaiting cleanup) before new requests are queued. Prevents disk \
            exhaustion from too many concurrent checkouts.""", availableSince = "3.3.0")
    @Getter
    int validateMaxTasks;

    @ConfigProperty(name = "apicurio.gitops.validate.hmac-key")
    @Info(category = CATEGORY_GITOPS, description = """
            Shared HMAC key for signing self-describing validation task IDs. \
            Required for multi-replica deployments so all replicas can verify \
            each other's task IDs. If unset, a random key is generated at startup \
            (single-replica only).""", availableSince = "3.4.0")
    Optional<String> validateHmacKeyConfig;

    @ConfigProperty(name = "apicurio.gitops.validate.grace-period.seconds", defaultValue = "5")
    @Info(category = CATEGORY_GITOPS, description = """
            Grace period in seconds before a replica starts validation for a task ID \
            it did not create, giving the replica that created it a chance to finish first. \
            If you cannot configure session affinity, or see too much repeated validation \
            work across replicas, increase it. The cost: if the replica that created the \
            task is lost, the result arrives up to this many seconds later. Keep it well \
            below how long your clients wait for a result, such as the CLI's --timeout \
            (300 seconds by default).""", availableSince = "3.4.0")
    @Getter
    int validateGracePeriodSeconds;

    private static final int MIN_HMAC_KEY_LENGTH = 32;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private byte[] validateHmacKey;

    @PostConstruct
    void initHmacKey() {
        if (validateHmacKeyConfig.isPresent()) {
            final byte[] keyBytes = validateHmacKeyConfig.get().getBytes(StandardCharsets.UTF_8);
            if (keyBytes.length < MIN_HMAC_KEY_LENGTH) {
                throw new ConfigurationException(
                        "apicurio.gitops.validate.hmac-key must be at least "
                        + MIN_HMAC_KEY_LENGTH + " bytes");
            }
            validateHmacKey = keyBytes;
        } else {
            final byte[] randomKey = new byte[MIN_HMAC_KEY_LENGTH];
            SECURE_RANDOM.nextBytes(randomKey);
            validateHmacKey = randomKey;
        }
    }

    public byte[] getValidateHmacKey() {
        return validateHmacKey.clone();
    }

    @ConfigProperty(name = "apicurio.gitops.validate.fetch.timeout.seconds", defaultValue = "120")
    @Info(category = CATEGORY_GITOPS, description = """
            Timeout for the sidecar to fetch a git ref during dry-run validation, in seconds.""", availableSince = "3.3.0")
    @Getter
    int validateFetchTimeoutSeconds;

    private volatile List<GitRepoConfig> repos;

    /**
     * Returns the list of configured Git repositories.
     * Supports two configuration styles:
     * <ul>
     *   <li>Single-repo shorthand: {@code apicurio.gitops.repo.dir} + {@code apicurio.gitops.repo.branch}</li>
     *   <li>Multi-repo indexed: {@code apicurio.gitops.repos.0.dir}, {@code apicurio.gitops.repos.0.branch}, etc.</li>
     * </ul>
     * Using both styles simultaneously is rejected with a {@link ConfigurationException}.
     */
    public List<GitRepoConfig> getRepos() {
        if (repos == null) {
            repos = buildRepoList();
        }
        return repos;
    }

    private List<GitRepoConfig> buildRepoList() {
        var indexed = readIndexedRepos();
        boolean hasShorthand = repoDir.isPresent() || repoBranch.isPresent()
                || repoTag.isPresent() || repoCommit.isPresent();

        if (!indexed.isEmpty() && hasShorthand) {
            throw new ConfigurationException(
                    "Cannot use both single-repo shorthand (apicurio.gitops.repo.dir/branch/tag/commit) "
                    + "and multi-repo indexed (apicurio.gitops.repos.N.*) configuration. "
                    + "Use one or the other.");
        }

        List<GitRepoConfig> result;
        if (!indexed.isEmpty()) {
            result = indexed;
        } else {
            // Single-repo shorthand (with defaults)
            result = List.of(createRepoConfig(
                    repoDir.orElse("default"),
                    repoDir.orElse("default"),
                    repoBranch,
                    repoTag,
                    repoCommit));
        }
        validateRepoList(result);
        return Collections.unmodifiableList(result);
    }

    /**
     * Reads indexed repository configuration from MicroProfile Config.
     * Uses dot-separated indexes ({@code apicurio.gitops.repos.0.dir}) which map
     * to environment variables ({@code APICURIO_GITOPS_REPOS_0_DIR}) via SmallRye's
     * standard underscore-to-dot conversion.
     */
    private List<GitRepoConfig> readIndexedRepos() {
        var config = ConfigProvider.getConfig();
        List<GitRepoConfig> result = new ArrayList<>();

        for (int i = 0; ; i++) {
            Optional<String> dir = config.getOptionalValue("apicurio.gitops.repos." + i + ".dir", String.class);
            if (dir.isEmpty()) {
                // Check for gaps: scan ahead to catch skipped indexes (e.g., repos.0, repos.2)
                for (int j = i + 1; j <= i + 10; j++) {
                    Optional<String> ahead = config.getOptionalValue("apicurio.gitops.repos." + j + ".dir", String.class);
                    if (ahead.isPresent()) {
                        throw new ConfigurationException("Missing apicurio.gitops.repos." + i + ".dir but repos."
                                + j + ".dir is set. Indexes must be dense (no gaps).");
                    }
                }
                break;
            }
            Optional<String> branch = config.getOptionalValue("apicurio.gitops.repos." + i + ".branch", String.class);
            Optional<String> tag = config.getOptionalValue("apicurio.gitops.repos." + i + ".tag", String.class);
            Optional<String> commit = config.getOptionalValue("apicurio.gitops.repos." + i + ".commit", String.class);
            String id = config.getOptionalValue("apicurio.gitops.repos." + i + ".id", String.class)
                    .orElse(dir.orElseThrow());
            result.add(createRepoConfig(id, dir.orElseThrow(), branch, tag, commit));
        }

        return result;
    }

    private static GitRepoConfig createRepoConfig(String id, String dir, Optional<String> branch,
            Optional<String> tag, Optional<String> commit) {
        int setCount = (branch.isPresent() ? 1 : 0) + (tag.isPresent() ? 1 : 0) + (commit.isPresent() ? 1 : 0);
        if (setCount > 1) {
            throw new ConfigurationException("GitOps repository '" + id
                    + "' specifies more than one of 'branch', 'tag', and 'commit'. Only one may be configured.");
        }
        if (commit.isPresent()) {
            String sha = commit.get().trim();
            if (!sha.matches("^[0-9a-fA-F]{40}$")) {
                throw new ConfigurationException("GitOps repository '" + id
                        + "' has invalid commit SHA '" + sha + "'. Expected a 40-character hex SHA.");
            }
            return new GitRepoConfig(id, dir, null, null, sha);
        }
        if (tag.isPresent()) {
            return new GitRepoConfig(id, dir, null, tag.get().trim(), null);
        }
        return new GitRepoConfig(id, dir, branch.orElse("main"), null, null);
    }

    static void validateRepoList(List<GitRepoConfig> repoList) {
        Set<String> ids = new HashSet<>();
        Set<String> dirRefs = new HashSet<>();
        for (GitRepoConfig repo : repoList) {
            if (!ids.add(repo.id())) {
                throw new ConfigurationException("Duplicate GitOps repository ID: '" + repo.id()
                        + "'. Each repository must have a unique ID.");
            }
            String dirRef = repo.dir() + ":" + repo.refKey();
            if (!dirRefs.add(dirRef)) {
                throw new ConfigurationException("Duplicate GitOps repository: dir='" + repo.dir()
                        + "', ref='" + repo.refKey()
                        + "'. The same directory and ref combination cannot be configured twice.");
            }
        }
    }

    @Override
    public String getStorageName() {
        return "gitops";
    }
}
