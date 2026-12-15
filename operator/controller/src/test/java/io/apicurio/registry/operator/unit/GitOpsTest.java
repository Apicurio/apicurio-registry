package io.apicurio.registry.operator.unit;

import io.apicurio.registry.operator.EnvironmentVariables;
import io.apicurio.registry.operator.api.v1.ApicurioRegistry3;
import io.apicurio.registry.operator.api.v1.ContainerNames;
import io.apicurio.registry.operator.api.v1.spec.AutoscalingSpec;
import io.apicurio.registry.operator.api.v1.spec.GitOpsMode;
import io.apicurio.registry.operator.feat.GitOps;
import io.apicurio.registry.operator.resource.ResourceFactory;
import io.apicurio.registry.operator.status.StatusManager;
import io.apicurio.registry.operator.status.ValidationErrorConditionManager;
import io.fabric8.kubernetes.api.model.ContainerBuilder;
import io.fabric8.kubernetes.api.model.EnvVar;
import io.fabric8.kubernetes.api.model.ObjectMeta;
import io.fabric8.kubernetes.api.model.PodSecurityContextBuilder;
import io.fabric8.kubernetes.api.model.PodSpec;
import io.fabric8.kubernetes.api.model.PodTemplateSpec;
import io.fabric8.kubernetes.api.model.apps.Deployment;
import io.fabric8.kubernetes.api.model.apps.DeploymentSpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

public class GitOpsTest {

    private static final ClassLoader CLASS_LOADER = GitOpsTest.class.getClassLoader();

    private ApicurioRegistry3 lastRegistry;

    @AfterEach
    void cleanup() {
        if (lastRegistry != null) {
            StatusManager.clean(lastRegistry);
            lastRegistry = null;
        }
    }

    @Test
    public void testPullHttpsConfiguration() {
        var registry = deserialize("k8s/examples/gitops/example-pull-https.yaml");
        var envVars = new LinkedHashMap<String, EnvVar>();
        var deployment = createDeployment();

        GitOps.configureGitOps(registry, deployment, envVars);

        assertThat(envVars.get(EnvironmentVariables.APICURIO_STORAGE_KIND).getValue())
                .isEqualTo("gitops");
        // GitOps storage is supported, so the operator doesn't enable the experimental features gate.
        assertThat(envVars).doesNotContainKey(EnvironmentVariables.APICURIO_FEATURES_EXPERIMENTAL_ENABLED);
        assertThat(envVars.get(EnvironmentVariables.APICURIO_POLLING_STORAGE_ID).getValue())
                .isEqualTo("prod");

        // Dir defaults to "default", no branch
        assertThat(envVars.get("APICURIO_GITOPS_REPOS_0_DIR").getValue()).isEqualTo("default");
        assertThat(envVars).doesNotContainKey("APICURIO_GITOPS_REPOS_0_BRANCH");

        // Sidecar has URL and default dir, no branch
        var sidecar = deployment.getSpec().getTemplate().getSpec().getContainers().stream()
                .filter(c -> ContainerNames.GITOPS_SYNC_CONTAINER_NAME.equals(c.getName()))
                .findFirst();
        assertThat(sidecar).isPresent();
        assertThat(sidecar.get().getEnv())
                .anyMatch(e -> "APICURIO_GITOPS_REPOS_0_URL".equals(e.getName()));
        assertThat(sidecar.get().getEnv())
                .anyMatch(e -> "APICURIO_GITOPS_REPOS_0_DIR".equals(e.getName())
                        && "default".equals(e.getValue()));
        assertThat(sidecar.get().getEnv())
                .noneMatch(e -> "APICURIO_GITOPS_REPOS_0_BRANCH".equals(e.getName()));
    }

    @Test
    public void testNoGitOpsSpec() {
        var registry = deserialize("k8s/examples/simple.apicurioregistry3.yaml");
        var envVars = new LinkedHashMap<String, EnvVar>();
        var deployment = createDeployment();

        GitOps.configureGitOps(registry, deployment, envVars);

        assertThat(envVars).isEmpty();
    }

    @Test
    public void testSidecarInjection() {
        var registry = deserialize("k8s/examples/gitops/example-multi-repo.yaml");
        var envVars = new LinkedHashMap<String, EnvVar>();
        var deployment = createDeployment();

        GitOps.configureGitOps(registry, deployment, envVars);

        var podSpec = deployment.getSpec().getTemplate().getSpec();

        // Verify volume was added
        assertThat(podSpec.getVolumes()).anyMatch(v -> "gitops-repos".equals(v.getName()));

        // Verify sidecar container was added
        var sidecar = podSpec.getContainers().stream()
                .filter(c -> ContainerNames.GITOPS_SYNC_CONTAINER_NAME.equals(c.getName()))
                .findFirst();
        assertThat(sidecar).isPresent();
        assertThat(sidecar.get().getImage()).contains("apicurio-registry-gitops-sync");

        // Verify sidecar has the volume mount
        assertThat(sidecar.get().getVolumeMounts())
                .anyMatch(vm -> "gitops-repos".equals(vm.getName()) && "/repos".equals(vm.getMountPath()));

        // Verify app container has the volume mount (writable for dry-run validation)
        var appContainer = podSpec.getContainers().stream()
                .filter(c -> "apicurio-registry-app".equals(c.getName()))
                .findFirst();
        assertThat(appContainer).isPresent();
        assertThat(appContainer.get().getVolumeMounts())
                .anyMatch(vm -> "gitops-repos".equals(vm.getName())
                        && "/repos".equals(vm.getMountPath()));
    }

    @Test
    public void testMultiRepoConfiguration() {
        var registry = deserialize("k8s/examples/gitops/example-multi-repo.yaml");
        var envVars = new LinkedHashMap<String, EnvVar>();
        var deployment = createDeployment();

        GitOps.configureGitOps(registry, deployment, envVars);

        // Registry env: both repos have dir set, registryId set
        assertThat(envVars.get(EnvironmentVariables.APICURIO_POLLING_STORAGE_ID).getValue())
                .isEqualTo("prod");
        assertThat(envVars.get("APICURIO_GITOPS_REPOS_0_DIR").getValue()).isEqualTo("platform");
        assertThat(envVars.get("APICURIO_GITOPS_REPOS_1_DIR").getValue()).isEqualTo("fulfillment");
        // Only repo 1 has branch
        assertThat(envVars).doesNotContainKey("APICURIO_GITOPS_REPOS_0_BRANCH");
        assertThat(envVars.get("APICURIO_GITOPS_REPOS_1_BRANCH").getValue()).isEqualTo("fulfillment");

        // Sidecar: both repos have URL and dir
        var sidecar = deployment.getSpec().getTemplate().getSpec().getContainers().stream()
                .filter(c -> ContainerNames.GITOPS_SYNC_CONTAINER_NAME.equals(c.getName()))
                .findFirst();
        assertThat(sidecar).isPresent();
        assertThat(sidecar.get().getEnv())
                .anyMatch(e -> "APICURIO_GITOPS_REPOS_0_URL".equals(e.getName()));
        assertThat(sidecar.get().getEnv())
                .anyMatch(e -> "APICURIO_GITOPS_REPOS_1_URL".equals(e.getName()));
        assertThat(sidecar.get().getEnv())
                .anyMatch(e -> "APICURIO_GITOPS_REPOS_1_BRANCH".equals(e.getName())
                        && "fulfillment".equals(e.getValue()));
    }

    @Test
    public void testPushMode() {
        var registry = deserialize("k8s/examples/gitops/example-push.yaml");
        lastRegistry = registry;
        var envVars = new LinkedHashMap<String, EnvVar>();
        var deployment = createDeployment();

        GitOps.configureGitOps(registry, deployment, envVars);

        assertThat(envVars.get(EnvironmentVariables.APICURIO_STORAGE_KIND).getValue())
                .isEqualTo("gitops");

        var sidecar = deployment.getSpec().getTemplate().getSpec().getContainers().stream()
                .filter(c -> ContainerNames.GITOPS_SYNC_CONTAINER_NAME.equals(c.getName()))
                .findFirst();
        assertThat(sidecar).isPresent();

        // Mode env var set to push
        assertThat(sidecar.get().getEnv())
                .anyMatch(e -> "APICURIO_GITOPS_MODE".equals(e.getName())
                        && "push".equals(e.getValue()));

        // SSH port exposed on sidecar
        assertThat(sidecar.get().getPorts())
                .anyMatch(p -> "ssh".equals(p.getName()) && p.getContainerPort() == 2222);

        // No repo env vars (no repos configured)
        assertThat(sidecar.get().getEnv())
                .noneMatch(e -> e.getName().startsWith("APICURIO_GITOPS_REPOS_"));
    }

    @Test
    public void testSidecarMergeWithExistingContainer() {
        var registry = deserialize("k8s/examples/gitops/example-pull-https.yaml");
        var envVars = new LinkedHashMap<String, EnvVar>();
        var deployment = createDeployment();

        // Pre-add a sidecar container (simulating user PTS) with custom image and env
        var existingSidecar = new ContainerBuilder()
                .withName(ContainerNames.GITOPS_SYNC_CONTAINER_NAME)
                .withImage("my-custom-sidecar:1.0")
                .addNewEnv().withName("CUSTOM_VAR").withValue("custom-value").endEnv()
                .addNewVolumeMount().withName("custom-volume").withMountPath("/custom").endVolumeMount()
                .build();
        deployment.getSpec().getTemplate().getSpec().getContainers().add(existingSidecar);

        GitOps.configureGitOps(registry, deployment, envVars);

        // Should have exactly one sidecar (not two)
        var sidecars = deployment.getSpec().getTemplate().getSpec().getContainers().stream()
                .filter(c -> ContainerNames.GITOPS_SYNC_CONTAINER_NAME.equals(c.getName()))
                .toList();
        assertThat(sidecars).hasSize(1);

        var sidecar = sidecars.get(0);

        // Custom image preserved (not overwritten)
        assertThat(sidecar.getImage()).isEqualTo("my-custom-sidecar:1.0");

        // Operator env vars prepended, user env vars preserved
        assertThat(sidecar.getEnv())
                .anyMatch(e -> "APICURIO_GITOPS_REPOS_0_URL".equals(e.getName()));
        assertThat(sidecar.getEnv())
                .anyMatch(e -> "CUSTOM_VAR".equals(e.getName()) && "custom-value".equals(e.getValue()));

        // Both volume mounts present (operator's + user's)
        assertThat(sidecar.getVolumeMounts())
                .anyMatch(vm -> "gitops-repos".equals(vm.getName()));
        assertThat(sidecar.getVolumeMounts())
                .anyMatch(vm -> "custom-volume".equals(vm.getName()));
    }

    @Test
    public void testPullSshSecretRef() {
        var registry = deserialize("k8s/examples/gitops/example-pull-ssh.yaml");
        var envVars = new LinkedHashMap<String, EnvVar>();
        var deployment = createDeployment();

        GitOps.configureGitOps(registry, deployment, envVars);

        var podSpec = deployment.getSpec().getTemplate().getSpec();

        // Verify SSH key secret volume was created with restricted permissions
        assertThat(podSpec.getVolumes())
                .anyMatch(v -> "gitops-ssh-keys-volume".equals(v.getName())
                        && v.getSecret() != null
                        && "gitops-ssh-keys".equals(v.getSecret().getSecretName())
                        && Integer.valueOf(0400).equals(v.getSecret().getDefaultMode()));

        // Verify sidecar has the SSH key volume mount and env var
        var sidecar = podSpec.getContainers().stream()
                .filter(c -> ContainerNames.GITOPS_SYNC_CONTAINER_NAME.equals(c.getName()))
                .findFirst().get();

        assertThat(sidecar.getVolumeMounts())
                .anyMatch(vm -> "gitops-ssh-keys-volume".equals(vm.getName()));

        assertThat(sidecar.getEnv())
                .anyMatch(e -> "APICURIO_GITOPS_PULL_SSH_KEYS".equals(e.getName())
                        && e.getValue().contains("id_ed25519"));
    }

    @Test
    public void testPushSecretRef() {
        var registry = deserialize("k8s/examples/gitops/example-push.yaml");
        lastRegistry = registry;
        var envVars = new LinkedHashMap<String, EnvVar>();
        var deployment = createDeployment();

        GitOps.configureGitOps(registry, deployment, envVars);

        var podSpec = deployment.getSpec().getTemplate().getSpec();

        // Verify authorized_keys secret volume was created (no restricted permissions)
        assertThat(podSpec.getVolumes())
                .anyMatch(v -> "gitops-push-authorized-keys-volume".equals(v.getName())
                        && v.getSecret() != null
                        && "gitops-push-authorized-keys".equals(v.getSecret().getSecretName()));

        // Verify sidecar has the authorized_keys env var
        var sidecar = podSpec.getContainers().stream()
                .filter(c -> ContainerNames.GITOPS_SYNC_CONTAINER_NAME.equals(c.getName()))
                .findFirst().get();

        assertThat(sidecar.getEnv())
                .anyMatch(e -> "APICURIO_GITOPS_PUSH_SSH_AUTHORIZED_KEYS".equals(e.getName())
                        && e.getValue().contains("authorized_keys"));
    }

    @Test
    void testPushModeMultiReplicaEnforcesSingleReplica() {
        final var registry = deserialize("k8s/examples/gitops/example-push-multi-replica.yaml");
        lastRegistry = registry;
        final var envVars = new LinkedHashMap<String, EnvVar>();
        final var deployment = createDeployment();
        deployment.getSpec().setReplicas(3);

        GitOps.configureGitOps(registry, deployment, envVars);

        assertThat(deployment.getSpec().getReplicas()).isEqualTo(1);
        assertThat(deployment.getSpec().getStrategy().getType()).isEqualTo("Recreate");
        assertThat(registry.getSpec().getApp().getReplicas()).isEqualTo(3);

        final var validationManager = StatusManager.get(registry)
                .getConditionManager(ValidationErrorConditionManager.class);
        assertThat(validationManager.getErrors())
                .containsExactly(GitOps.ERROR_PUSH_MODE_MULTI_REPLICA);
    }

    @Test
    void testPushModeAutoscalingEnforcesSingleReplica() {
        final var registry = deserialize("k8s/examples/gitops/example-push-autoscaling.yaml");
        lastRegistry = registry;
        final var envVars = new LinkedHashMap<String, EnvVar>();
        final var deployment = createDeployment();

        GitOps.configureGitOps(registry, deployment, envVars);

        assertThat(deployment.getSpec().getReplicas()).isEqualTo(1);
        assertThat(deployment.getSpec().getStrategy().getType()).isEqualTo("Recreate");
        assertThat(GitOps.isPushMode(registry)).isTrue();

        final var validationManager = StatusManager.get(registry)
                .getConditionManager(ValidationErrorConditionManager.class);
        assertThat(validationManager.getErrors())
                .containsExactly(GitOps.ERROR_PUSH_MODE_AUTOSCALING);
    }

    @Test
    void testPushModeReplicasAndAutoscalingRecordsBothErrors() {
        final var registry = deserialize(
                "k8s/examples/gitops/example-push-replicas-and-autoscaling.yaml");
        lastRegistry = registry;
        final var envVars = new LinkedHashMap<String, EnvVar>();
        final var deployment = createDeployment();
        deployment.getSpec().setReplicas(3);

        GitOps.configureGitOps(registry, deployment, envVars);

        assertThat(deployment.getSpec().getReplicas()).isEqualTo(1);

        final var validationManager = StatusManager.get(registry)
                .getConditionManager(ValidationErrorConditionManager.class);
        assertThat(validationManager.getErrors())
                .containsExactlyInAnyOrder(
                        GitOps.ERROR_PUSH_MODE_MULTI_REPLICA,
                        GitOps.ERROR_PUSH_MODE_AUTOSCALING);
    }

    @Test
    void testPushModeSingleReplicaNoErrorsRecreateStrategy() {
        final var registry = deserialize("k8s/examples/gitops/example-push.yaml");
        lastRegistry = registry;
        final var envVars = new LinkedHashMap<String, EnvVar>();
        final var deployment = createDeployment();
        deployment.getSpec().setReplicas(1);

        GitOps.configureGitOps(registry, deployment, envVars);

        assertThat(deployment.getSpec().getReplicas()).isEqualTo(1);
        assertThat(deployment.getSpec().getStrategy().getType()).isEqualTo("Recreate");

        final var validationManager = StatusManager.get(registry)
                .getConditionManager(ValidationErrorConditionManager.class);
        assertThat(validationManager.hasErrors()).isFalse();
    }

    @Test
    void testPullModePreservesReplicasAndStrategy() {
        final var registry = deserialize("k8s/examples/gitops/example-pull-https.yaml");
        lastRegistry = registry;
        registry.getSpec().getApp().setReplicas(3);
        final var envVars = new LinkedHashMap<String, EnvVar>();
        final var deployment = createDeployment();
        deployment.getSpec().setReplicas(3);

        GitOps.configureGitOps(registry, deployment, envVars);

        assertThat(deployment.getSpec().getReplicas()).isEqualTo(3);
        assertThat(deployment.getSpec().getStrategy()).isNull();

        final var validationManager = StatusManager.get(registry)
                .getConditionManager(ValidationErrorConditionManager.class);
        assertThat(validationManager.hasErrors()).isFalse();
    }

    @Test
    void testPushModeAutoscalingMinMaxOneStillRecordsError() {
        final var registry = deserialize("k8s/examples/gitops/example-push-autoscaling.yaml");
        lastRegistry = registry;
        registry.getSpec().getApp().getAutoscaling().setMinReplicas(1);
        registry.getSpec().getApp().getAutoscaling().setMaxReplicas(1);
        final var envVars = new LinkedHashMap<String, EnvVar>();
        final var deployment = createDeployment();
        deployment.getSpec().setReplicas(1);

        GitOps.configureGitOps(registry, deployment, envVars);

        assertThat(deployment.getSpec().getReplicas()).isEqualTo(1);

        final var validationManager = StatusManager.get(registry)
                .getConditionManager(ValidationErrorConditionManager.class);
        assertThat(validationManager.getErrors())
                .containsExactly(GitOps.ERROR_PUSH_MODE_AUTOSCALING);
    }

    @Test
    void testSwitchFromPushToPullModeRestoresReplicasAndHpa() {
        final var registry = deserialize("k8s/examples/gitops/example-push-autoscaling.yaml");
        lastRegistry = registry;

        // First reconcile: push mode with autoscaling — enforcement kicks in, HPA should be blocked
        final var pushDeployment = createDeployment();
        GitOps.configureGitOps(registry, pushDeployment, new LinkedHashMap<>());

        assertThat(pushDeployment.getSpec().getReplicas()).isEqualTo(1);
        assertThat(pushDeployment.getSpec().getStrategy().getType()).isEqualTo("Recreate");
        assertThat(GitOps.isPushMode(registry)).isTrue();
        final var validationManager = StatusManager.get(registry)
                .getConditionManager(ValidationErrorConditionManager.class);
        assertThat(validationManager.hasErrors()).isTrue();

        // Switch to pull mode
        StatusManager.clean(registry);
        registry.getSpec().getApp().getStorage().getGitops().setMode(GitOpsMode.PULL);

        // Second reconcile: pull mode — HPA should be active, strategy unchanged by configureGitOps
        final var pullDeployment = createDeployment();
        pullDeployment.getSpec().setReplicas(1);
        GitOps.configureGitOps(registry, pullDeployment, new LinkedHashMap<>());

        assertThat(GitOps.isPushMode(registry)).isFalse();
        assertThat(pullDeployment.getSpec().getReplicas()).isEqualTo(1);
        final var pullValidationManager = StatusManager.get(registry)
                .getConditionManager(ValidationErrorConditionManager.class);
        assertThat(pullValidationManager.hasErrors()).isFalse();
    }

    @Test
    void testIsEnabled() {
        var registry = deserialize("k8s/examples/gitops/example-pull-https.yaml");
        assertThat(GitOps.isEnabled(registry)).isTrue();
    }

    @Test
    void testIsNotEnabledForSimpleCR() {
        var registry = deserialize("k8s/examples/simple.apicurioregistry3.yaml");
        assertThat(GitOps.isEnabled(registry)).isFalse();
    }

    @Test
    void testHmacKeyEnvVarPointsAtGeneratedSecret() {
        var registry = deserialize("k8s/examples/gitops/example-pull-https.yaml");
        var envVars = new LinkedHashMap<String, EnvVar>();
        var deployment = createDeployment();

        GitOps.configureGitOps(registry, deployment, envVars);

        var hmacEnvVar = envVars.get(EnvironmentVariables.APICURIO_GITOPS_VALIDATE_HMAC_KEY);
        assertThat(hmacEnvVar).isNotNull();
        assertThat(hmacEnvVar.getValue()).isNull();
        assertThat(hmacEnvVar.getValueFrom()).isNotNull();
        assertThat(hmacEnvVar.getValueFrom().getSecretKeyRef()).isNotNull();
        assertThat(hmacEnvVar.getValueFrom().getSecretKeyRef().getName())
                .isEqualTo(GitOps.getHmacSecretName(registry));
        assertThat(hmacEnvVar.getValueFrom().getSecretKeyRef().getKey())
                .isEqualTo(GitOps.HMAC_SECRET_DATA_KEY);
    }

    @Test
    void testHmacKeyEnvVarDoesNotOverrideUserValue() {
        var registry = deserialize("k8s/examples/gitops/example-pull-https.yaml");
        var envVars = new LinkedHashMap<String, EnvVar>();
        // Simulate spec.app.env already having set this var, as AppDeploymentResource.desired()
        // seeds the map from spec.app.env before calling any feature.
        envVars.put(EnvironmentVariables.APICURIO_GITOPS_VALIDATE_HMAC_KEY,
                new EnvVar(EnvironmentVariables.APICURIO_GITOPS_VALIDATE_HMAC_KEY, "user-supplied", null));
        var deployment = createDeployment();

        GitOps.configureGitOps(registry, deployment, envVars);

        assertThat(envVars.get(EnvironmentVariables.APICURIO_GITOPS_VALIDATE_HMAC_KEY).getValue())
                .isEqualTo("user-supplied");
    }

    @Test
    void testOperatorManagedPersistenceUsesGeneratedClaimName() {
        var registry = deserialize("k8s/examples/gitops/example-push-persistent.yaml");
        lastRegistry = registry;
        var envVars = new LinkedHashMap<String, EnvVar>();
        var deployment = createDeployment();

        GitOps.configureGitOps(registry, deployment, envVars);

        var podSpec = deployment.getSpec().getTemplate().getSpec();
        var volume = podSpec.getVolumes().stream()
                .filter(v -> "gitops-repos".equals(v.getName())).findFirst();
        assertThat(volume).isPresent();
        assertThat(volume.get().getEmptyDir()).isNull();
        assertThat(volume.get().getPersistentVolumeClaim()).isNotNull();
        assertThat(volume.get().getPersistentVolumeClaim().getClaimName())
                .isEqualTo(GitOps.getPersistentVolumeClaimName(registry));

        assertThat(GitOps.isOperatorManagedPersistentVolumeClaim(registry)).isTrue();

        // Push mode's single-replica enforcement still applies
        assertThat(deployment.getSpec().getReplicas()).isEqualTo(1);
        assertThat(deployment.getSpec().getStrategy().getType()).isEqualTo("Recreate");
    }

    @Test
    void testExistingClaimIsUsedDirectlyAndNotOperatorManaged() {
        var registry = deserialize("k8s/examples/gitops/example-pull-existing-claim.yaml");
        lastRegistry = registry;
        var envVars = new LinkedHashMap<String, EnvVar>();
        var deployment = createDeployment();

        GitOps.configureGitOps(registry, deployment, envVars);

        var podSpec = deployment.getSpec().getTemplate().getSpec();
        var volume = podSpec.getVolumes().stream()
                .filter(v -> "gitops-repos".equals(v.getName())).findFirst();
        assertThat(volume).isPresent();
        assertThat(volume.get().getPersistentVolumeClaim()).isNotNull();
        assertThat(volume.get().getPersistentVolumeClaim().getClaimName()).isEqualTo("my-gitops-pvc");

        // The operator doesn't own/manage a PVC the user pointed it at
        assertThat(GitOps.isOperatorManagedPersistentVolumeClaim(registry)).isFalse();

        // Persistence still enforces single replica and Recreate, even with an existingClaim
        assertThat(deployment.getSpec().getReplicas()).isEqualTo(1);
        assertThat(deployment.getSpec().getStrategy().getType()).isEqualTo("Recreate");
    }

    @Test
    void testPersistenceEnforcesSingleReplicaEvenInPullMode() {
        var registry = deserialize("k8s/examples/gitops/example-pull-existing-claim.yaml");
        lastRegistry = registry;
        registry.getSpec().getApp().setReplicas(3);
        var envVars = new LinkedHashMap<String, EnvVar>();
        var deployment = createDeployment();
        deployment.getSpec().setReplicas(3);

        GitOps.configureGitOps(registry, deployment, envVars);

        assertThat(deployment.getSpec().getReplicas()).isEqualTo(1);
        assertThat(deployment.getSpec().getStrategy().getType()).isEqualTo("Recreate");

        var validationManager = StatusManager.get(registry)
                .getConditionManager(ValidationErrorConditionManager.class);
        assertThat(validationManager.getErrors()).containsExactly(GitOps.ERROR_PERSISTENCE_MULTI_REPLICA);
    }

    @Test
    void testPersistenceWithAutoscalingRecordsPersistenceSpecificError() {
        var registry = deserialize("k8s/examples/gitops/example-pull-existing-claim.yaml");
        lastRegistry = registry;
        registry.getSpec().getApp().setAutoscaling(AutoscalingSpec.builder()
                .enabled(true).minReplicas(1).maxReplicas(5).build());
        var envVars = new LinkedHashMap<String, EnvVar>();
        var deployment = createDeployment();

        GitOps.configureGitOps(registry, deployment, envVars);

        assertThat(deployment.getSpec().getReplicas()).isEqualTo(1);
        assertThat(deployment.getSpec().getStrategy().getType()).isEqualTo("Recreate");

        var validationManager = StatusManager.get(registry)
                .getConditionManager(ValidationErrorConditionManager.class);
        assertThat(validationManager.getErrors()).containsExactly(GitOps.ERROR_PERSISTENCE_AUTOSCALING);
    }

    @Test
    void testNoVolumeChangeWhenPersistenceIsNotConfigured() {
        var registry = deserialize("k8s/examples/gitops/example-pull-https.yaml");
        var envVars = new LinkedHashMap<String, EnvVar>();
        var deployment = createDeployment();

        GitOps.configureGitOps(registry, deployment, envVars);

        var volume = deployment.getSpec().getTemplate().getSpec().getVolumes().stream()
                .filter(v -> "gitops-repos".equals(v.getName())).findFirst();
        assertThat(volume).isPresent();
        assertThat(volume.get().getEmptyDir()).isNotNull();
        assertThat(volume.get().getPersistentVolumeClaim()).isNull();
        assertThat(GitOps.isOperatorManagedPersistentVolumeClaim(registry)).isFalse();

        // No fsGroup is set without persistence: the emptyDir case doesn't need it.
        assertThat(deployment.getSpec().getTemplate().getSpec().getSecurityContext()).isNull();
    }

    @Test
    void testPersistenceSetsFsGroupByDefault() {
        var registry = deserialize("k8s/examples/gitops/example-push-persistent.yaml");
        lastRegistry = registry;
        var envVars = new LinkedHashMap<String, EnvVar>();
        var deployment = createDeployment();

        GitOps.configureGitOps(registry, deployment, envVars);

        var securityContext = deployment.getSpec().getTemplate().getSpec().getSecurityContext();
        assertThat(securityContext).isNotNull();
        assertThat(securityContext.getFsGroup()).isEqualTo(0L);
    }

    @Test
    void testPersistenceSetsFsGroupForExistingClaimToo() {
        var registry = deserialize("k8s/examples/gitops/example-pull-existing-claim.yaml");
        lastRegistry = registry;
        var envVars = new LinkedHashMap<String, EnvVar>();
        var deployment = createDeployment();

        GitOps.configureGitOps(registry, deployment, envVars);

        var securityContext = deployment.getSpec().getTemplate().getSpec().getSecurityContext();
        assertThat(securityContext).isNotNull();
        assertThat(securityContext.getFsGroup()).isEqualTo(0L);
    }

    @Test
    void testManagePermissionsFalseDisablesFsGroup() {
        var registry = deserialize("k8s/examples/gitops/example-push-persistent.yaml");
        lastRegistry = registry;
        registry.getSpec().getApp().getStorage().getGitops().getPersistence().setManagePermissions(false);
        var envVars = new LinkedHashMap<String, EnvVar>();
        var deployment = createDeployment();

        GitOps.configureGitOps(registry, deployment, envVars);

        assertThat(deployment.getSpec().getTemplate().getSpec().getSecurityContext()).isNull();
    }

    @Test
    void testUserSuppliedFsGroupIsNotOverridden() {
        var registry = deserialize("k8s/examples/gitops/example-push-persistent.yaml");
        lastRegistry = registry;
        var envVars = new LinkedHashMap<String, EnvVar>();
        var deployment = createDeployment();
        // Simulate a user-supplied securityContext.fsGroup via podTemplateSpec, already merged
        // into the deployment before GitOps.configureGitOps() runs.
        deployment.getSpec().getTemplate().getSpec().setSecurityContext(
                new PodSecurityContextBuilder().withFsGroup(2000L)
                        .build());

        GitOps.configureGitOps(registry, deployment, envVars);

        assertThat(deployment.getSpec().getTemplate().getSpec().getSecurityContext().getFsGroup())
                .isEqualTo(2000L);
    }


    private ApicurioRegistry3 deserialize(String path) {
        return ResourceFactory.deserialize(path, ApicurioRegistry3.class, CLASS_LOADER);
    }

    private Deployment createDeployment() {
        var appContainer = new ContainerBuilder()
                .withName("apicurio-registry-app")
                .build();
        var deployment = new Deployment();
        deployment.setMetadata(new ObjectMeta());
        deployment.getMetadata().setName("test-deployment");
        deployment.setSpec(new DeploymentSpec());
        deployment.getSpec().setTemplate(new PodTemplateSpec());
        deployment.getSpec().getTemplate().setSpec(new PodSpec());
        deployment.getSpec().getTemplate().getSpec().setContainers(new ArrayList<>(List.of(appContainer)));
        return deployment;
    }
}
