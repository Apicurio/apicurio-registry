package io.apicurio.tests.gitops;

import io.apicurio.registry.client.RegistryClientFactory;
import io.apicurio.registry.client.common.RegistryClientOptions;
import io.apicurio.registry.utils.tests.TestUtils;
import io.apicurio.tests.gitops.infra.GitOpsTopology;
import io.apicurio.tests.gitops.infra.GitPushHelper;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import io.fabric8.kubernetes.client.LocalPortForward;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class GitOpsTopologyPullIT extends GitOpsTopologyIT {

    private static final Logger LOGGER = LoggerFactory.getLogger(GitOpsTopologyPullIT.class);
    private static final int GIT_DAEMON_PORT = 9418;

    private GitOpsTopology topology;
    private KubernetesClient kubernetesClient;
    private LocalPortForward portForward;

    private boolean isCsdMode() {
        return Boolean.parseBoolean(System.getProperty("gitops.topology.csd"));
    }

    @Override
    protected void doSetup() throws Exception {
        if (isCsdMode()) {
            setupCsd();
        } else {
            setupCi();
        }
    }

    private void setupCi() throws Exception {
        LOGGER.info("CI mode: starting pull-mode Testcontainers topology");
        topology = new GitOpsTopology();
        topology.start();

        registryClient = RegistryClientFactory.create(
                RegistryClientOptions.create(topology.getRegistryUrl(), vertx)
                        .requestTimeout(10_000, 60_000)
                        .retry(true, 5, 250));

        pushHelper = new GitPushHelper(topology.getHostGitUrl());
    }

    private void setupCsd() {
        LOGGER.info("CSD mode: connecting to operator-deployed registry and git-server");
        final String namespace = System.getProperty("test.namespace",
                "apicurio-registry-e2e");

        final String registryUrl = TestUtils.getRegistryV3ApiUrl();
        registryClient = RegistryClientFactory.create(
                RegistryClientOptions.create(registryUrl, vertx)
                        .requestTimeout(10_000, 60_000)
                        .retry(true, 5, 250));

        kubernetesClient = new KubernetesClientBuilder().build();
        final var gitServerPods = kubernetesClient.pods().inNamespace(namespace)
                .withLabel("app", "gitops-git-server").list();
        if (gitServerPods.getItems().isEmpty()) {
            throw new IllegalStateException(
                    "No git-server pod found with label app=gitops-git-server in namespace " + namespace);
        }
        if (gitServerPods.getItems().size() > 1) {
            LOGGER.warn("Multiple git-server pods found ({}), using the first one",
                    gitServerPods.getItems().size());
        }
        final String podName = gitServerPods.getItems().get(0).getMetadata().getName();
        LOGGER.info("Port-forwarding to git-server pod '{}'", podName);

        portForward = kubernetesClient.pods().inNamespace(namespace)
                .withName(podName)
                .portForward(GIT_DAEMON_PORT);

        final String gitUrl = "git://localhost:" + portForward.getLocalPort() + "/default";
        LOGGER.info("Git-server available at {}", gitUrl);
        pushHelper = new GitPushHelper(gitUrl);
    }

    @Override
    protected void doTeardown() {
        if (portForward != null) {
            try {
                portForward.close();
            } catch (Exception e) {
                LOGGER.warn("Error closing port-forward", e);
            }
        }
        if (kubernetesClient != null) {
            kubernetesClient.close();
        }
        if (topology != null) {
            topology.close();
        }
    }
}
