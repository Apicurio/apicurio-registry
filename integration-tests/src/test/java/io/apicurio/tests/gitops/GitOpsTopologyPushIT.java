package io.apicurio.tests.gitops;

import io.apicurio.registry.client.RegistryClientFactory;
import io.apicurio.registry.client.common.RegistryClientOptions;
import io.apicurio.tests.gitops.infra.GitOpsPushTopology;
import io.apicurio.tests.gitops.infra.GitOpsTestFixture;
import io.apicurio.tests.gitops.infra.GitPushHelper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class GitOpsTopologyPushIT extends GitOpsTopologyIT {

    private static final Logger LOGGER = LoggerFactory.getLogger(GitOpsTopologyPushIT.class);

    private GitOpsPushTopology topology;

    private boolean isCsdMode() {
        return Boolean.parseBoolean(System.getProperty("gitops.topology.csd"));
    }

    @Override
    protected void doSetup() throws Exception {
        if (isCsdMode()) {
            setupCsdPush();
        } else {
            setupCi();
        }
    }

    private void setupCi() throws Exception {
        LOGGER.info("CI mode: starting push-mode Testcontainers topology");
        topology = new GitOpsPushTopology();
        topology.start();

        registryClient = RegistryClientFactory.create(
                RegistryClientOptions.create(topology.getRegistryUrl(), vertx)
                        .requestTimeout(10_000, 60_000)
                        .retry(true, 5, 250));

        pushHelper = new GitPushHelper(topology.getSshUrl(), topology.getPrivateKeyPath());

        LOGGER.info("Pushing seed data to sidecar via SSH...");
        GitOpsTestFixture.pushSeedData(pushHelper);
        LOGGER.info("Seed data pushed");
    }

    private void setupCsdPush() {
        // CSD push mode requires the gitops-push profile in ApicurioTesting/apicurio-testing#19.
        // The profile provides SSH secrets and deploys a push-mode CR. Once available,
        // this method should build a GitPushHelper against ssh://git@<registry-svc>:2222/repos/default.
        throw new UnsupportedOperationException(
                "CSD push mode not yet implemented — requires gitops-push profile "
                        + "(see ApicurioTesting/apicurio-testing#19)");
    }

    @Override
    protected void doTeardown() {
        if (topology != null) {
            topology.close();
        }
    }
}
