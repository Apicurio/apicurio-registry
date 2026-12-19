package io.apicurio.registry.storage.impl.gitops;

import io.apicurio.registry.storage.impl.polling.PollingDataFile;
import io.apicurio.registry.storage.impl.polling.PollingStorageConfig;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Verifies branch resolution behavior in {@link GitRepo} and {@link GitManager}
 * when a configured branch is absent vs. intentionally unset (HEAD fallback).
 */
class GitRepoBranchTest {

    @TempDir
    Path workspace;

    private GitManager manager;

    @AfterEach
    void tearDown() {
        if (manager != null) {
            manager.close();
        }
    }

    @Test
    void failsWhenConfiguredBranchIsMissingInsteadOfFallingBackToHead() throws Exception {
        createRepo("repo", "dev", "dev-only.txt");

        manager = new GitManager();
        manager.log = LoggerFactory.getLogger(GitManager.class);
        manager.config = config(List.of(new GitRepoConfig("repo", "repo", "prod")));
        manager.start();

        assertThatThrownBy(() -> manager.poll())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("prod");
    }

    @Test
    void recoversAndPreservesOtherRepoChangesOnceMissingBranchAppears() throws Exception {
        createRepo("repo-a", "main", "a.txt");
        createRepo("repo-b", "dev", "b-dev.txt");

        manager = new GitManager();
        manager.log = LoggerFactory.getLogger(GitManager.class);
        manager.config = config(List.of(
                new GitRepoConfig("repo-a", "repo-a", "main"),
                new GitRepoConfig("repo-b", "repo-b", "prod")));
        manager.start();

        assertThatThrownBy(() -> manager.poll())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("prod");

        // Create the expected 'prod' branch with its own content
        Path repoBPath = workspace.resolve("repo-b");
        try (var git = Git.open(repoBPath.toFile())) {
            git.checkout().setCreateBranch(true).setName("prod").call();
            Files.writeString(repoBPath.resolve("b-prod.txt"), "prod", StandardCharsets.UTF_8);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("add prod file").setSign(false).call();
        }

        var result = manager.poll();
        assertThat(result.isHasChanges()).isTrue();
        assertThat(result.getFiles()).extracting(PollingDataFile::getPath)
                .contains("a.txt", "b-prod.txt");
    }

    @Test
    void resolvesHeadWhenBranchIsNotConfigured() throws Exception {
        createRepo("validation-repo", "feature", "v.txt");

        var repo = new GitRepo(
                LoggerFactory.getLogger(GitRepo.class),
                new GitRepoConfig("validation", "validation-repo", null),
                workspace.toString(),
                mock(PollingStorageConfig.class));
        try {
            assertThat(repo.tryOpen()).isTrue();
            var head = repo.resolveHead();
            assertThat(head).isNotNull();
            assertThat(head.getFullMessage()).contains("add v.txt");
        } finally {
            repo.close();
        }
    }

    private void createRepo(String dir, String branch, String file) throws Exception {
        var path = Files.createDirectories(workspace.resolve(dir));
        try (var git = Git.init().setDirectory(path.toFile()).setInitialBranch(branch).call()) {
            Files.writeString(path.resolve(file), file, StandardCharsets.UTF_8);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("add " + file).setSign(false).call();
        }
    }

    private GitOpsConfig config(List<GitRepoConfig> repos) {
        var config = mock(GitOpsConfig.class);
        when(config.getWorkspace()).thenReturn(workspace.toString());
        when(config.getRepos()).thenReturn(repos);
        return config;
    }
}
