package io.apicurio.registry.operator.it;

import io.apicurio.registry.operator.api.v1.ApicurioRegistry3;
import io.apicurio.registry.operator.feat.GitOps;
import io.apicurio.registry.operator.resource.ResourceFactory;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.fabric8.kubernetes.api.model.SecretVolumeSourceBuilder;
import io.fabric8.kubernetes.api.model.VolumeBuilder;
import io.fabric8.kubernetes.api.model.VolumeMountBuilder;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.util.List;

import static io.apicurio.registry.operator.Tags.FEATURE;
import static io.apicurio.registry.operator.Tags.FEATURE_A;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.eclipse.microprofile.config.ConfigProvider.getConfig;
import static org.hamcrest.Matchers.equalTo;

/**
 * Covers the PVC-backed persistence acceptance criterion from #11132 -- push-mode data must
 * survive the pod being replaced -- against a real cluster, not just the generated Kubernetes
 * objects that {@code GitOpsTest} (a unit test) checks.
 * <p>
 * Requires the target cluster's storage class to be backed by a CSI driver that advertises
 * {@code fsGroupPolicy: File}; see {@link ITBase#storageClassSupportsFsGroup}. Neither of this
 * project's usual test clusters provides that out of the box (kind's bundled
 * {@code local-path-provisioner} and minikube's {@code storage-provisioner} addon are both
 * {@code hostPath}-backed, and the kubelet unconditionally skips fsGroup handling for those), so
 * CI installs the {@code csi-driver-host-path} reference driver as a fixture and points
 * {@link ITBase#GITOPS_PV_STORAGE_CLASS_PROP} at the StorageClass it registers. Against any other
 * cluster whose default storage class already uses a real CSI driver (any managed Kubernetes
 * offering does), this runs unmodified with no property needed.
 */
@QuarkusTest
@Tag(FEATURE)
@Tag(FEATURE_A)
public class GitOpsPersistentVolumeITTest extends ITBase {

    private static final Logger log = LoggerFactory.getLogger(GitOpsPersistentVolumeITTest.class);

    @Test
    @DisplayName("GitOps push mode with a PersistentVolumeClaim: data survives pod replacement")
    void testPersistedDataSurvivesPodReplacement() throws Exception {
        var storageClassName = getConfig().getOptionalValue(GITOPS_PV_STORAGE_CLASS_PROP, String.class)
                .orElse(null);

        var supported = storageClassSupportsFsGroup(storageClassName);
        if (!supported) {
            var reason = String.format(
                    "Storage class %s is not backed by a CSI driver advertising fsGroupPolicy: File "
                            + "(fsGroup is unconditionally skipped for hostPath/local volumes, which "
                            + "is what this cluster's storage class is likely backed by) -- "
                            + "skipping. Set %s to a CSI-backed StorageClass to run this test; "
                            + "see the GitOps CI workflow for how it installs one.",
                    storageClassName == null ? "<cluster default>" : storageClassName,
                    GITOPS_PV_STORAGE_CLASS_PROP);
            log.warn(reason);
            Assumptions.assumeTrue(false, reason);
        }

        // Generate SSH keys in a job pod (keepAlive so we can read the files)
        String publicKey;
        String privateKey;
        try (var keyGenJob = jobManager.runJob("""
                ssh-keygen -t ed25519 -f /tmp/gitops-key -N "" -q
                """, "alpine/git:latest", List.of(), List.of(), true)) {
            keyGenJob.waitForCompletion();
            publicKey = keyGenJob.readFile("/tmp/gitops-key.pub");
            privateKey = keyGenJob.readFile("/tmp/gitops-key");
        }

        client.resource(new SecretBuilder()
                .withNewMetadata()
                .withName("gitops-push-persistent-authorized-keys")
                .withNamespace(namespace)
                .endMetadata()
                .addToStringData("authorized_keys", publicKey)
                .build()).create();

        client.resource(new SecretBuilder()
                .withNewMetadata()
                .withName("gitops-push-persistent-private-key")
                .withNamespace(namespace)
                .endMetadata()
                .addToStringData("id_ed25519", privateKey)
                .build()).create();

        applyTestDataConfigMap();

        var registry = ResourceFactory.deserialize(
                "/k8s/examples/gitops/example-push-persistent.yaml", ApicurioRegistry3.class);
        registry.getMetadata().setNamespace(namespace);
        registry.getSpec().getApp().getIngress().setHost(ingressManager.getIngressHost("app"));
        registry.getSpec().getUi().getIngress().setHost(ingressManager.getIngressHost("ui"));
        registry.getSpec().getApp().getStorage().getGitops().getPush().getAuthorizedKeys()
                .setName("gitops-push-persistent-authorized-keys");
        if (storageClassName != null) {
            registry.getSpec().getApp().getStorage().getGitops().getPersistence()
                    .setStorageClassName(storageClassName);
        }

        client.resource(registry).create();

        // Wait for the pod to exist (not necessarily ready — push mode isn't ready until data
        // is pushed)
        await().atMost(MEDIUM_DURATION).ignoreExceptions().untilAsserted(() ->
                assertThat(client.pods().inNamespace(namespace)
                        .withLabel("app", registry.getMetadata().getName())
                        .list().getItems()).isNotEmpty());

        var claimName = GitOps.getPersistentVolumeClaimName(registry);
        await().atMost(SHORT_DURATION).ignoreExceptions().untilAsserted(() ->
                assertThat(client.persistentVolumeClaims().inNamespace(namespace)
                        .withName(claimName).get().getStatus().getPhase()).isEqualTo("Bound"));
        log.info("PersistentVolumeClaim {} is bound", claimName);

        var sshServiceName = GitOps.getSshServiceName(registry);
        await().atMost(SHORT_DURATION).ignoreExceptions().untilAsserted(() ->
                assertThat(client.services().inNamespace(namespace)
                        .withName(sshServiceName).get()).isNotNull());

        log.info("SSH service {} created, pushing test data", sshServiceName);

        var extraVolumes = List.of(
                new VolumeBuilder().withName("ssh-key")
                        .withSecret(new SecretVolumeSourceBuilder()
                                .withSecretName("gitops-push-persistent-private-key")
                                .withDefaultMode(0400).build())
                        .build(),
                new VolumeBuilder().withName("test-data")
                        .withNewConfigMap().withName("gitops-test-data").endConfigMap()
                        .build());
        var extraMounts = List.of(
                new VolumeMountBuilder().withName("ssh-key")
                        .withMountPath("/secrets").withReadOnly(true).build(),
                new VolumeMountBuilder().withName("test-data")
                        .withMountPath("/test-data").withReadOnly(true).build());

        try (var pushJob = jobManager.runJob(String.format("""
                set -ex
                export HOME=/tmp

                for attempt in $(seq 1 30); do
                  if ssh-keyscan -p 2222 %s 2>/dev/null | grep -q ssh; then
                    echo "SSH server reachable (attempt $attempt)"
                    break
                  fi
                  echo "Waiting for SSH server... (attempt $attempt)"
                  sleep 2
                done

                mkdir -p ~/.ssh
                cp /secrets/id_ed25519 ~/.ssh/id_ed25519
                chmod 600 ~/.ssh/id_ed25519
                ssh-keyscan -p 2222 %s >> ~/.ssh/known_hosts 2>/dev/null

                # Create a git repo from test data (includes a registry.registry.yaml
                # matching registryId "prod" -- a push with no matching config fails
                # with "Data source does not contain a registry configuration").
                mkdir -p /tmp/repo/content
                for f in /test-data/*; do
                  name=$(basename "$f")
                  target=$(echo "$name" | sed 's/---/\\//g')
                  mkdir -p "/tmp/repo/$(dirname "$target")"
                  cp "$f" "/tmp/repo/$target"
                done
                cd /tmp/repo
                git init -b main
                git add -A
                git -c user.name=test -c user.email=test@test commit -m "init"

                git remote add registry ssh://git@%s:2222/repos/default
                GIT_SSH_COMMAND="ssh -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -i /tmp/.ssh/id_ed25519" \\
                  git push registry main
                """, sshServiceName, sshServiceName, sshServiceName),
                "alpine/git:latest", extraVolumes, extraMounts)) {
            boolean pushSucceeded = pushJob.waitAndIsSuccessful();
            if (!pushSucceeded) {
                log.error("Push job failed. Logs:\n{}", pushJob.getLogs());
            }
            assertThat(pushSucceeded).as("Push job should succeed").isTrue();
        }

        log.info("Test data pushed, waiting for registry to load");

        var deploymentName = registry.getMetadata().getName() + "-app-deployment";
        await().atMost(LONG_DURATION).ignoreExceptions().untilAsserted(() ->
                assertThat(client.apps().deployments()
                        .inNamespace(namespace)
                        .withName(deploymentName).get()
                        .getStatus().getReadyReplicas()).isEqualTo(1));

        int port = portForwardToRegistry(registry);
        await().atMost(LONG_DURATION).ignoreExceptions().untilAsserted(() -> given()
                .get(new URI("http://localhost:" + port + "/apis/registry/v3/groups"))
                .then()
                .statusCode(200)
                .body("count", equalTo(1)));

        log.info("Initial push loaded successfully. Deleting the app pod to force replacement "
                + "(this is what a rollout, a node drain, or an eviction all do) without any new push.");

        portForwardManager.stopAll();

        var originalPodUid = client.pods().inNamespace(namespace)
                .withLabel("app", registry.getMetadata().getName())
                .list().getItems().stream()
                .filter(p -> p.getMetadata().getName().startsWith(deploymentName))
                .findFirst().orElseThrow().getMetadata().getUid();

        client.pods().inNamespace(namespace)
                .withLabel("app", registry.getMetadata().getName())
                .delete();

        // Don't rely on an intermediate readyReplicas==0 state: a plain pod delete (as opposed
        // to a template change) is handled by the ReplicaSet controller directly, and the old
        // pod can still count as ready for a moment while terminating, overlapping with the new
        // one -- so that transient isn't reliably observable between polls. Instead wait for a
        // *different* pod (by UID) to exist and for the Deployment to be ready again, which is
        // what actually proves a replacement happened, with no new push, on the PVC-backed volume.
        await().atMost(LONG_DURATION).ignoreExceptions().untilAsserted(() -> {
            var currentPod = client.pods().inNamespace(namespace)
                    .withLabel("app", registry.getMetadata().getName())
                    .list().getItems().stream()
                    .filter(p -> p.getMetadata().getName().startsWith(deploymentName))
                    .findFirst();
            assertThat(currentPod).isPresent();
            assertThat(currentPod.get().getMetadata().getUid()).isNotEqualTo(originalPodUid);
        });

        await().atMost(LONG_DURATION).ignoreExceptions().untilAsserted(() ->
                assertThat(client.apps().deployments()
                        .inNamespace(namespace)
                        .withName(deploymentName).get()
                        .getStatus().getReadyReplicas()).isEqualTo(1));

        log.info("Replacement pod is ready. Confirming the previously pushed data is still "
                + "served, with no new push.");

        int newPort = portForwardToRegistry(registry);
        await().atMost(LONG_DURATION).ignoreExceptions().untilAsserted(() -> given()
                .get(new URI("http://localhost:" + newPort + "/apis/registry/v3/groups"))
                .then()
                .statusCode(200)
                .body("count", equalTo(1)));
    }

    private void applyTestDataConfigMap() {
        var configMap = client.load(
                GitOpsPersistentVolumeITTest.class.getResourceAsStream(
                        "/k8s/examples/gitops/gitops-test-data.configmap.yaml"))
                .items();
        configMap.forEach(r -> {
            r.getMetadata().setNamespace(namespace);
            client.resource(r).createOrReplace();
        });
    }

    private int portForwardToRegistry(ApicurioRegistry3 registry) {
        var serviceName = registry.getMetadata().getName() + "-app-service";
        await().atMost(SHORT_DURATION).ignoreExceptions().untilAsserted(() ->
                assertThat(client.services().inNamespace(namespace)
                        .withName(serviceName).get()).isNotNull());
        int port = portForwardManager.startServicePortForward(serviceName, 8080);
        log.info("Registry available at http://localhost:{}", port);
        return port;
    }
}
