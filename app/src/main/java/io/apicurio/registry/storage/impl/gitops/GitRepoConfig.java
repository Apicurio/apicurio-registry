package io.apicurio.registry.storage.impl.gitops;

/**
 * Configuration for a single Git repository in the GitOps storage.
 *
 * @param id unique identifier for this repo (derived from directory name or index)
 * @param dir directory name of the Git repository, relative to the workspace
 * @param branch branch to read from (when not pinned to a tag or commit)
 * @param tag tag to pin to (mutually exclusive with branch and commit)
 * @param commit exact commit SHA to pin to (mutually exclusive with branch and tag)
 */
public record GitRepoConfig(String id, String dir, String branch, String tag, String commit) {

    public GitRepoConfig(String id, String dir, String branch) {
        this(id, dir, branch, null, null);
    }

    public String refKey() {
        if (commit != null) {
            return "commit:" + commit;
        }
        if (tag != null) {
            return "tag:" + tag;
        }
        return "branch:" + branch;
    }
}
