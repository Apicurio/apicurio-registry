package io.apicurio.tests.gitops.infra;

import io.apicurio.registry.utils.tests.TestUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.testcontainers.containers.BindMode;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.output.Slf4jLogConsumer;
import org.testcontainers.containers.wait.strategy.Wait;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

public class GitOpsPushTopology implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(GitOpsPushTopology.class);

    private static final String SIDECAR_IMAGE = System.getProperty(
            "gitops-sync-image",
            "quay.io/apicurio/apicurio-registry-gitops-sync:latest-snapshot");

    private static final String REGISTRY_IMAGE = System.getProperty(
            "registry3-image",
            "quay.io/apicurio/apicurio-registry:latest-snapshot");

    private static final int SSH_PORT = 2222;

    private final Network network;
    private final GenericContainer<?> sidecar;
    private final GenericContainer<?> registry;
    private final Path sharedVolume;
    private final Path keyDir;

    public GitOpsPushTopology() throws IOException, InterruptedException {
        this.sharedVolume = Files.createTempDirectory("gitops-push-topology-");
        sharedVolume.toFile().setReadable(true, false);
        sharedVolume.toFile().setWritable(true, false);
        sharedVolume.toFile().setExecutable(true, false);

        this.keyDir = Files.createTempDirectory("gitops-push-keys-");
        generateSshKeypair();

        this.network = Network.newNetwork();

        this.sidecar = new GenericContainer<>(SIDECAR_IMAGE)
                .withNetwork(network)
                .withNetworkAliases("gitops-sync")
                .withEnv("APICURIO_GITOPS_MODE", "push")
                .withEnv("APICURIO_GITOPS_SECURITY", "dev")
                .withEnv("APICURIO_GITOPS_PUSH_SSH_AUTHORIZED_KEYS", "/secrets/authorized_keys")
                .withEnv("APICURIO_GITOPS_WORKSPACE", "/repos")
                .withEnv("APICURIO_GITOPS_REPO_DIR", "default")
                .withEnv("APICURIO_GITOPS_REPO_BRANCH", "main")
                .withFileSystemBind(sharedVolume.toString(), "/repos", BindMode.READ_WRITE)
                .withFileSystemBind(keyDir.resolve("id_ed25519.pub").toString(),
                        "/secrets/authorized_keys", BindMode.READ_ONLY)
                .withExposedPorts(SSH_PORT)
                .waitingFor(Wait.forLogMessage(".*SSH server started.*", 1)
                        .withStartupTimeout(Duration.ofSeconds(120)));

        this.registry = new GenericContainer<>(REGISTRY_IMAGE)
                .withNetwork(network)
                .withNetworkAliases("registry")
                .withEnv("APICURIO_STORAGE_KIND", "gitops")
                .withEnv("APICURIO_STORAGE_SQL_KIND", "h2")
                .withEnv("APICURIO_FEATURES_EXPERIMENTAL_ENABLED", "true")
                .withEnv("APICURIO_GITOPS_WORKSPACE", "/repos")
                .withEnv("APICURIO_GITOPS_REPO_DIR", "/repos/default")
                .withEnv("APICURIO_GITOPS_REPO_BRANCH", "main")
                .withEnv("APICURIO_POLLING_STORAGE_ID", GitOpsTestFixture.REGISTRY_ID)
                .withEnv("APICURIO_POLLING_STORAGE_POLL_PERIOD", "PT5S")
                .withFileSystemBind(sharedVolume.toString(), "/repos", BindMode.READ_ONLY)
                .withExposedPorts(8080, 9000)
                // /health/live (not /health/ready): registry isn't "ready" until seed data is pushed
                .waitingFor(Wait.forHttp("/health/live").forPort(9000)
                        .withStartupTimeout(Duration.ofSeconds(120)));
    }

    public void start() {
        final long startTime = System.currentTimeMillis();

        LOGGER.info("Starting sidecar (push mode)...");
        sidecar.start();
        sidecar.followOutput(new Slf4jLogConsumer(LOGGER).withPrefix("sidecar"));

        LOGGER.info("Starting registry (gitops mode)...");
        registry.start();
        registry.followOutput(new Slf4jLogConsumer(LOGGER).withPrefix("registry"));

        final long elapsed = System.currentTimeMillis() - startTime;
        LOGGER.info("Push topology started in {} ms. Registry at {}", elapsed, getRegistryUrl());
    }

    public String getRegistryUrl() {
        return TestUtils.getRegistryV3ApiUrl(registry.getMappedPort(8080));
    }

    public String getSshUrl() {
        return "ssh://git@localhost:" + sidecar.getMappedPort(SSH_PORT) + "/repos/default";
    }

    public Path getPrivateKeyPath() {
        return keyDir.resolve("id_ed25519");
    }

    private void generateSshKeypair() throws IOException, InterruptedException {
        final Path privateKey = keyDir.resolve("id_ed25519");
        final ProcessBuilder pb = new ProcessBuilder(
                "ssh-keygen", "-t", "ed25519", "-f", privateKey.toString(), "-N", "", "-q");
        pb.redirectErrorStream(true);
        final Process process = pb.start();
        final String output = new String(process.getInputStream().readAllBytes());
        final int exitCode = process.waitFor();
        if (exitCode != 0) {
            throw new IOException("ssh-keygen failed (exit " + exitCode + "): " + output);
        }
        LOGGER.info("Generated SSH keypair in {}", keyDir);
    }

    @Override
    public void close() {
        LOGGER.info("Stopping push topology...");
        stopContainer(registry);
        stopContainer(sidecar);
        try {
            network.close();
        } catch (Exception e) {
            LOGGER.warn("Error closing network", e);
        }
        GitOpsTestFixture.deleteTempDir(sharedVolume);
        GitOpsTestFixture.deleteTempDir(keyDir);
    }

    private static void stopContainer(GenericContainer<?> container) {
        try {
            container.stop();
        } catch (Exception e) {
            LOGGER.warn("Error stopping container", e);
        }
    }
}
