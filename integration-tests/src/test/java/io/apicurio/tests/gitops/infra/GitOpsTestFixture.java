package io.apicurio.tests.gitops.infra;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;

public final class GitOpsTestFixture {

    private static final Logger LOGGER = LoggerFactory.getLogger(GitOpsTestFixture.class);

    public static final String GROUP_ID = "foo";
    public static final String ARTIFACT_ID = "petstore";
    public static final String REGISTRY_ID = "e2e-test";

    private static final String REGISTRY_YAML = String.join("\n",
            "$type: registry-v0",
            "registryId: " + REGISTRY_ID,
            "globalRules:",
            "  - ruleType: VALIDITY",
            "    config: FULL",
            "properties: []"
    );

    private static final String GROUP_YAML = String.join("\n",
            "$type: group-v0",
            "registryIds: [" + REGISTRY_ID + "]",
            "groupId: " + GROUP_ID
    );

    private static final String ARTIFACT_YAML = String.join("\n",
            "$type: artifact-v0",
            "registryIds: [" + REGISTRY_ID + "]",
            "groupId: " + GROUP_ID,
            "artifactId: " + ARTIFACT_ID,
            "artifactType: OPENAPI",
            "versions:",
            "  - version: \"1\"",
            "    state: ENABLED",
            "    content: ./content/petstore-1.0.0.yaml",
            "rules:",
            "  - ruleType: COMPATIBILITY",
            "    config: BACKWARD"
    );

    private static final String PETSTORE_CONTENT = String.join("\n",
            "openapi: \"3.0.0\"",
            "info:",
            "  version: 1.0.0",
            "  title: Swagger Petstore",
            "paths: {}"
    );

    private GitOpsTestFixture() {
    }

    public static void pushSeedData(GitPushHelper pushHelper) throws Exception {
        pushHelper.addFile("registry.registry.yaml", REGISTRY_YAML);
        pushHelper.addFile("group-foo.registry.yaml", GROUP_YAML);
        pushHelper.addFile("artifact-petstore.registry.yaml", ARTIFACT_YAML);
        pushHelper.addFile("content/petstore-1.0.0.yaml", PETSTORE_CONTENT);
        pushHelper.pushCommit("Initial test data");
    }

    public static String seedScript() {
        return String.join(" && ",
                "mkdir -p /tmp/seed/content",
                "cd /tmp/seed",
                "git init --initial-branch=main",
                "git config user.email 'test@apicurio.io'",
                "git config user.name 'Test Init'",
                writeFileCommand("registry.registry.yaml", REGISTRY_YAML),
                writeFileCommand("group-foo.registry.yaml", GROUP_YAML),
                writeFileCommand("artifact-petstore.registry.yaml", ARTIFACT_YAML),
                writeFileCommand("content/petstore-1.0.0.yaml", PETSTORE_CONTENT),
                "git add .",
                "git commit -m 'Initial test data'",
                "git clone --bare /tmp/seed /repos/default",
                "rm -rf /tmp/seed"
        );
    }

    private static String writeFileCommand(String path, String content) {
        final StringBuilder sb = new StringBuilder("printf '%s\\n'");
        for (final String line : content.split("\n")) {
            sb.append(" '").append(line.replace("'", "'\\''")).append("'");
        }
        sb.append(" > ").append(path);
        return sb.toString();
    }

    public static void deleteTempDir(Path dir) {
        if (dir == null) {
            return;
        }
        try {
            Files.walk(dir)
                    .sorted(Comparator.reverseOrder())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException e) {
                            LOGGER.trace("Could not delete {}", p, e);
                        }
                    });
        } catch (IOException e) {
            LOGGER.warn("Error cleaning directory {}", dir, e);
        }
    }
}
