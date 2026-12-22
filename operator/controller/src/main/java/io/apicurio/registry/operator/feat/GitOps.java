package io.apicurio.registry.operator.feat;

import io.apicurio.registry.operator.Configuration;
import io.apicurio.registry.operator.api.v1.ApicurioRegistry3;
import io.apicurio.registry.operator.api.v1.ApicurioRegistry3Spec;
import io.apicurio.registry.operator.api.v1.spec.AppSpec;
import io.apicurio.registry.operator.api.v1.spec.AutoscalingSpec;
import io.apicurio.registry.operator.api.v1.spec.ComponentSpec;
import io.apicurio.registry.operator.api.v1.spec.GitOpsMode;
import io.apicurio.registry.operator.api.v1.spec.GitOpsPersistenceSpec;
import io.apicurio.registry.operator.api.v1.spec.GitOpsPullSpec;
import io.apicurio.registry.operator.api.v1.spec.GitOpsPushSpec;
import io.apicurio.registry.operator.api.v1.spec.GitOpsRepoSpec;
import io.apicurio.registry.operator.api.v1.spec.GitOpsSpec;
import io.apicurio.registry.operator.api.v1.spec.StorageSpec;
import io.apicurio.registry.operator.api.v1.spec.StorageType;
import io.apicurio.registry.operator.status.StatusManager;
import io.apicurio.registry.operator.status.ValidationErrorConditionManager;
import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.ContainerBuilder;
import io.fabric8.kubernetes.api.model.ContainerPortBuilder;
import io.fabric8.kubernetes.api.model.EmptyDirVolumeSource;
import io.fabric8.kubernetes.api.model.EnvVar;
import io.fabric8.kubernetes.api.model.ExecActionBuilder;
import io.fabric8.kubernetes.api.model.IntOrString;
import io.fabric8.kubernetes.api.model.PodSecurityContextBuilder;
import io.fabric8.kubernetes.api.model.PodSpec;
import io.fabric8.kubernetes.api.model.ProbeBuilder;
import io.fabric8.kubernetes.api.model.TCPSocketActionBuilder;
import io.fabric8.kubernetes.api.model.EnvVarBuilder;
import io.fabric8.kubernetes.api.model.VolumeBuilder;
import io.fabric8.kubernetes.api.model.VolumeMountBuilder;
import io.fabric8.kubernetes.api.model.apps.Deployment;
import io.fabric8.kubernetes.api.model.apps.DeploymentStrategyBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static io.apicurio.registry.operator.EnvironmentVariables.APICURIO_GITOPS_MODE;
import static io.apicurio.registry.operator.EnvironmentVariables.APICURIO_GITOPS_REPOS_BRANCH_SUFFIX;
import static io.apicurio.registry.operator.EnvironmentVariables.APICURIO_GITOPS_REPOS_DIR_SUFFIX;
import static io.apicurio.registry.operator.EnvironmentVariables.APICURIO_GITOPS_REPOS_PREFIX;
import static io.apicurio.registry.operator.EnvironmentVariables.APICURIO_GITOPS_REPOS_URL_SUFFIX;
import static io.apicurio.registry.operator.EnvironmentVariables.APICURIO_GITOPS_VALIDATE_HMAC_KEY;
import static io.apicurio.registry.operator.EnvironmentVariables.APICURIO_POLLING_STORAGE_ID;
import static io.apicurio.registry.operator.EnvironmentVariables.APICURIO_STORAGE_KIND;
import static io.apicurio.registry.operator.api.v1.ContainerNames.GITOPS_SYNC_CONTAINER_NAME;
import static io.apicurio.registry.operator.api.v1.ContainerNames.REGISTRY_APP_CONTAINER_NAME;
import io.apicurio.registry.operator.utils.SecretKeyRefTool;

import static io.apicurio.registry.operator.resource.app.AppDeploymentResource.addEnvVar;
import static io.apicurio.registry.operator.utils.Utils.isBlank;
import static java.util.Optional.ofNullable;

public class GitOps {

    private static final Logger log = LoggerFactory.getLogger(GitOps.class);

    private static final String VOLUME_NAME = "gitops-repos";
    private static final String MOUNT_PATH = "/repos";
    public static final int SSH_PORT = 2222;
    public static final String SSH_PORT_NAME = "ssh";
    private static final String DEFAULT_REPO_DIR = "default";
    // Octal 0400 (r--------): read-only for the owner
    private static final int OWNER_READ_ONLY_MODE = 256;
    // Group 0 ("root" group), matching the group-0 convention the app and GitOps sidecar images
    // already use for their own baked-in directories. Applied as the pod's fsGroup so a freshly
    // provisioned PersistentVolumeClaim is writable by the non-root sidecar too.
    private static final long PERSISTENCE_FS_GROUP = 0L;
    // The key inside the GitOpsValidateHmacSecretResource Secret's data map.
    public static final String HMAC_SECRET_DATA_KEY = "hmac-key";

    public static void configureGitOps(ApicurioRegistry3 primary, Deployment deployment,
            Map<String, EnvVar> env) {
        ofNullable(primary.getSpec()).map(ApicurioRegistry3Spec::getApp).map(AppSpec::getStorage)
                .map(StorageSpec::getGitops).ifPresent(gitOps -> {

                    // GitOps storage is supported since 3.4.0, so the experimental features gate is
                    // not set. Setting it here would also allow every other experimental feature.
                    addEnvVar(env, APICURIO_STORAGE_KIND, "gitops");

                    // Shared across every replica (GitOpsValidateHmacSecretResource), so all
                    // replicas can verify each other's self-describing validation task IDs
                    // (#10836, #9600). A value the user set directly in spec.app.env wins, since
                    // addEnvVar() only sets a key that isn't already present.
                    addEnvVar(env, new EnvVarBuilder()
                            .withName(APICURIO_GITOPS_VALIDATE_HMAC_KEY)
                            .withNewValueFrom()
                                .withNewSecretKeyRef()
                                    .withName(getHmacSecretName(primary))
                                    .withKey(HMAC_SECRET_DATA_KEY)
                                .endSecretKeyRef()
                            .endValueFrom()
                            .build());

                    if (!isBlank(gitOps.getRegistryId())) {
                        addEnvVar(env, APICURIO_POLLING_STORAGE_ID, gitOps.getRegistryId());
                    }

                    var repos = ofNullable(gitOps.getRepos()).orElse(List.of());
                    var mode = ofNullable(gitOps.getMode()).orElse(GitOpsMode.PULL);
                    var persistenceEnabled = isPersistenceEnabled(gitOps);

                    if (mode == GitOpsMode.PUSH || persistenceEnabled) {
                        enforceSingleReplica(primary, deployment, mode == GitOpsMode.PUSH,
                                persistenceEnabled);
                    }

                    configureRegistryRepoEnvVars(repos, env);
                    configureVolume(primary, gitOps, deployment);
                    configureSidecar(gitOps, repos, mode, deployment);

                    if (mode == GitOpsMode.PUSH && repos.isEmpty()) {
                        log.warn("GitOps push mode is configured without any repos. "
                                + "Make sure to configure SSH authorized keys and volume mounts "
                                + "via podTemplateSpec for the sidecar container.");
                    }

                    log.debug("GitOps storage configured: mode={}, registryId={}, {} repo(s)",
                            mode.getValue(), gitOps.getRegistryId(), repos.size());
                });
    }

    private static void configureRegistryRepoEnvVars(List<GitOpsRepoSpec> repos, Map<String, EnvVar> env) {
        for (int i = 0; i < repos.size(); i++) {
            var repo = repos.get(i);
            var prefix = APICURIO_GITOPS_REPOS_PREFIX + i;

            addEnvVar(env, prefix + APICURIO_GITOPS_REPOS_DIR_SUFFIX,
                    !isBlank(repo.getDir()) ? repo.getDir() : DEFAULT_REPO_DIR);

            if (!isBlank(repo.getBranch())) {
                addEnvVar(env, prefix + APICURIO_GITOPS_REPOS_BRANCH_SUFFIX, repo.getBranch());
            }
            if (!isBlank(repo.getTag())) {
                addEnvVar(env, prefix + APICURIO_GITOPS_REPOS_TAG_SUFFIX, repo.getTag());
            }
            if (!isBlank(repo.getCommit())) {
                addEnvVar(env, prefix + APICURIO_GITOPS_REPOS_COMMIT_SUFFIX, repo.getCommit());
            }
        }
    }

    private static void configureVolume(ApicurioRegistry3 primary, GitOpsSpec gitOps, Deployment deployment) {
        var podSpec = deployment.getSpec().getTemplate().getSpec();

        if (podSpec.getVolumes() == null) {
            podSpec.setVolumes(new ArrayList<>());
        }

        var claimName = getEffectivePersistentVolumeClaimName(primary, gitOps);

        boolean volumeExists = podSpec.getVolumes().stream()
                .anyMatch(v -> VOLUME_NAME.equals(v.getName()));
        if (!volumeExists) {
            var volume = claimName != null
                    ? new VolumeBuilder()
                            .withName(VOLUME_NAME)
                            .withNewPersistentVolumeClaim(claimName, false)
                            .build()
                    : new VolumeBuilder()
                            .withName(VOLUME_NAME)
                            .withEmptyDir(new EmptyDirVolumeSource())
                            .build();
            podSpec.getVolumes().add(volume);
        }

        if (claimName != null) {
            configurePersistenceFsGroup(gitOps, podSpec);
        }

        podSpec.getContainers().stream()
                .filter(c -> REGISTRY_APP_CONTAINER_NAME.equals(c.getName()))
                .findFirst()
                .ifPresent(appContainer -> {
                    if (appContainer.getVolumeMounts() == null) {
                        appContainer.setVolumeMounts(new ArrayList<>());
                    }
                    boolean mountExists = appContainer.getVolumeMounts().stream()
                            .anyMatch(vm -> VOLUME_NAME.equals(vm.getName()));
                    if (!mountExists) {
                        appContainer.getVolumeMounts().add(new VolumeMountBuilder()
                                .withName(VOLUME_NAME)
                                .withMountPath(MOUNT_PATH)
                                .build());
                    }
                });
    }

    /**
     * A freshly provisioned PersistentVolumeClaim is typically root-owned {@code 0755} by the CSI
     * driver, which hides the image's writable {@code /repos} and blocks the non-root GitOps sync
     * sidecar from creating its git repository there (the sidecar and the app container both run
     * under group {@code 0}, following the images' own "arbitrary UID, group 0" convention, but a
     * PVC mount replaces the image's directory entirely and brings none of that with it).
     * <p>
     * Setting {@code fsGroup: 0} on the pod matches that same group-0 convention and is the
     * standard Kubernetes mechanism for this: on CSI drivers that support it, the kubelet
     * recursively chgrp's the volume to the given GID after mounting. Not every driver honors
     * {@code fsGroup}, so {@code persistence.managePermissions} (default {@code true}) lets a user
     * opt out and apply their own fix instead, such as a root {@code initContainer} doing
     * {@code chown -R :0 /repos && chmod -R g+rwX /repos} via {@code podTemplateSpec}.
     * <p>
     * Only ever sets {@code fsGroup} when the pod's {@code securityContext} doesn't already specify
     * one, so a value the user set directly via {@code podTemplateSpec} always wins.
     */
    private static void configurePersistenceFsGroup(GitOpsSpec gitOps, PodSpec podSpec) {
        if (!isManagePermissionsEnabled(gitOps)) {
            return;
        }

        if (podSpec.getSecurityContext() == null) {
            podSpec.setSecurityContext(new PodSecurityContextBuilder().build());
        }

        if (podSpec.getSecurityContext().getFsGroup() == null) {
            podSpec.getSecurityContext().setFsGroup(PERSISTENCE_FS_GROUP);
        }
    }

    private static boolean isManagePermissionsEnabled(GitOpsSpec gitOps) {
        return ofNullable(gitOps.getPersistence())
                .map(GitOpsPersistenceSpec::getManagePermissions)
                .orElse(true);
    }

    private static void configureSidecar(GitOpsSpec gitOps, List<GitOpsRepoSpec> repos,
            GitOpsMode mode, Deployment deployment) {
        var sidecarEnv = buildSidecarEnv(repos, mode);

        Container sidecar = getOrCreateSidecar(deployment);

        if (isBlank(sidecar.getImage())) {
            sidecar.setImage(Configuration.getGitOpsSyncImage());
        }

        ensureSidecarVolumeMount(sidecar);

        if (mode == GitOpsMode.PUSH) {
            ensureSshPort(sidecar);
        }

        // Mount SSH secrets from pull/push spec
        configureSshSecrets(gitOps, deployment, sidecarEnv);

        if (sidecar.getReadinessProbe() == null) {
            configureReadinessProbe(sidecar, repos, mode);
        }

        if (sidecar.getEnv() == null) {
            sidecar.setEnv(new ArrayList<>());
        }
        sidecarEnv.addAll(sidecar.getEnv());
        sidecar.setEnv(sidecarEnv);
    }

    private static List<EnvVar> buildSidecarEnv(List<GitOpsRepoSpec> repos, GitOpsMode mode) {
        var sidecarEnv = new ArrayList<EnvVar>();

        sidecarEnv.add(new EnvVarBuilder()
                .withName(APICURIO_GITOPS_MODE)
                .withValue(mode.getValue()).build());

        for (int i = 0; i < repos.size(); i++) {
            var repo = repos.get(i);
            var prefix = APICURIO_GITOPS_REPOS_PREFIX + i;

            sidecarEnv.add(new EnvVarBuilder()
                    .withName(prefix + APICURIO_GITOPS_REPOS_DIR_SUFFIX)
                    .withValue(!isBlank(repo.getDir()) ? repo.getDir() : DEFAULT_REPO_DIR).build());

            if (!isBlank(repo.getUrl())) {
                sidecarEnv.add(new EnvVarBuilder()
                        .withName(prefix + APICURIO_GITOPS_REPOS_URL_SUFFIX)
                        .withValue(repo.getUrl()).build());
            }

            if (!isBlank(repo.getBranch())) {
                sidecarEnv.add(new EnvVarBuilder()
                        .withName(prefix + APICURIO_GITOPS_REPOS_BRANCH_SUFFIX)
                        .withValue(repo.getBranch()).build());
            }

            if (!isBlank(repo.getTag())) {
                sidecarEnv.add(new EnvVarBuilder()
                        .withName(prefix + APICURIO_GITOPS_REPOS_TAG_SUFFIX)
                        .withValue(repo.getTag()).build());
            }

            if (!isBlank(repo.getCommit())) {
                sidecarEnv.add(new EnvVarBuilder()
                        .withName(prefix + APICURIO_GITOPS_REPOS_COMMIT_SUFFIX)
                        .withValue(repo.getCommit()).build());
            }
        }
        return sidecarEnv;
    }

    private static Container getOrCreateSidecar(Deployment deployment) {
        var podSpec = deployment.getSpec().getTemplate().getSpec();

        Container sidecar = podSpec.getContainers().stream()
                .filter(c -> GITOPS_SYNC_CONTAINER_NAME.equals(c.getName()))
                .findFirst()
                .orElse(null);

        if (sidecar == null) {
            sidecar = new ContainerBuilder()
                    .withName(GITOPS_SYNC_CONTAINER_NAME)
                    .build();
            podSpec.getContainers().add(sidecar);
        }
        return sidecar;
    }

    private static void ensureSidecarVolumeMount(Container sidecar) {
        if (sidecar.getVolumeMounts() == null) {
            sidecar.setVolumeMounts(new ArrayList<>());
        }
        boolean mountExists = sidecar.getVolumeMounts().stream()
                .anyMatch(vm -> VOLUME_NAME.equals(vm.getName()));
        if (!mountExists) {
            sidecar.getVolumeMounts().add(new VolumeMountBuilder()
                    .withName(VOLUME_NAME)
                    .withMountPath(MOUNT_PATH)
                    .build());
        }
    }

    private static void ensureSshPort(Container sidecar) {
        if (sidecar.getPorts() == null) {
            sidecar.setPorts(new ArrayList<>());
        }
        boolean sshPortExists = sidecar.getPorts().stream()
                .anyMatch(p -> SSH_PORT_NAME.equals(p.getName()));
        if (!sshPortExists) {
            sidecar.getPorts().add(new ContainerPortBuilder()
                    .withName(SSH_PORT_NAME)
                    .withContainerPort(SSH_PORT)
                    .withProtocol("TCP")
                    .build());
        }
    }

    private static void configureReadinessProbe(Container sidecar, List<GitOpsRepoSpec> repos,
            GitOpsMode mode) {
        if (mode == GitOpsMode.PUSH) {
            sidecar.setReadinessProbe(new ProbeBuilder()
                    .withTcpSocket(new TCPSocketActionBuilder()
                            .withPort(new IntOrString(SSH_PORT)).build())
                    .withInitialDelaySeconds(5)
                    .withPeriodSeconds(10)
                    .build());
        } else {
            var firstRepoDir = repos.isEmpty() ? DEFAULT_REPO_DIR
                    : (!isBlank(repos.get(0).getDir()) ? repos.get(0).getDir() : DEFAULT_REPO_DIR);
            sidecar.setReadinessProbe(new ProbeBuilder()
                    .withExec(new ExecActionBuilder()
                            .withCommand("test", "-d",
                                    MOUNT_PATH + "/" + firstRepoDir + "/.git")
                            .build())
                    .withInitialDelaySeconds(5)
                    .withPeriodSeconds(10)
                    .build());
        }
    }

    private static void configureSshSecrets(GitOpsSpec gitOps, Deployment deployment,
            List<EnvVar> sidecarEnv) {
        // Pull SSH keys
        var sshKeys = new SecretKeyRefTool(
                ofNullable(gitOps.getPull()).map(GitOpsPullSpec::getSshKeys).orElse(null),
                "id_ed25519").withDefaultMode(OWNER_READ_ONLY_MODE);
        if (sshKeys.isValid()) {
            sshKeys.applySecretVolume(deployment, GITOPS_SYNC_CONTAINER_NAME);
            sidecarEnv.add(new EnvVarBuilder()
                    .withName("APICURIO_GITOPS_PULL_SSH_KEYS")
                    .withValue(sshKeys.getSecretVolumeKeyPath()).build());
        }

        // Pull known_hosts
        var knownHosts = new SecretKeyRefTool(
                ofNullable(gitOps.getPull()).map(GitOpsPullSpec::getKnownHosts).orElse(null),
                "known_hosts");
        if (knownHosts.isValid()) {
            knownHosts.applySecretVolume(deployment, GITOPS_SYNC_CONTAINER_NAME);
            sidecarEnv.add(new EnvVarBuilder()
                    .withName("APICURIO_GITOPS_PULL_SSH_KNOWN_HOSTS")
                    .withValue(knownHosts.getSecretVolumeKeyPath()).build());
        }

        // Push authorized_keys
        var authorizedKeys = new SecretKeyRefTool(
                ofNullable(gitOps.getPush()).map(GitOpsPushSpec::getAuthorizedKeys).orElse(null),
                "authorized_keys");
        if (authorizedKeys.isValid()) {
            authorizedKeys.applySecretVolume(deployment, GITOPS_SYNC_CONTAINER_NAME);
            sidecarEnv.add(new EnvVarBuilder()
                    .withName("APICURIO_GITOPS_PUSH_SSH_AUTHORIZED_KEYS")
                    .withValue(authorizedKeys.getSecretVolumeKeyPath()).build());
        }

        // Push host key
        var hostKey = new SecretKeyRefTool(
                ofNullable(gitOps.getPush()).map(GitOpsPushSpec::getHostKey).orElse(null),
                "ssh_host_key").withDefaultMode(OWNER_READ_ONLY_MODE);
        if (hostKey.isValid()) {
            hostKey.applySecretVolume(deployment, GITOPS_SYNC_CONTAINER_NAME);
            sidecarEnv.add(new EnvVarBuilder()
                    .withName("APICURIO_GITOPS_PUSH_SSH_HOST_KEY")
                    .withValue(hostKey.getSecretVolumeKeyPath()).build());
        }
    }

    public static final String ERROR_PUSH_MODE_MULTI_REPLICA =
            "GitOps push mode supports a single replica, so the operator runs one replica "
                    + "and ignores spec.app.replicas. "
                    + "Set spec.app.replicas to 1, or switch to pull mode.";

    public static final String ERROR_PUSH_MODE_AUTOSCALING =
            "GitOps push mode supports a single replica, so the operator runs one replica "
                    + "and does not create a HorizontalPodAutoscaler. "
                    + "Disable spec.app.autoscaling, or switch to pull mode.";

    public static final String ERROR_PERSISTENCE_MULTI_REPLICA =
            "GitOps persistence (spec.app.storage.gitops.persistence) supports a single replica, "
                    + "so the operator runs one replica and ignores spec.app.replicas. "
                    + "Set spec.app.replicas to 1, or remove persistence.";

    public static final String ERROR_PERSISTENCE_AUTOSCALING =
            "GitOps persistence (spec.app.storage.gitops.persistence) supports a single replica, "
                    + "so the operator runs one replica and does not create a HorizontalPodAutoscaler. "
                    + "Disable spec.app.autoscaling, or remove persistence.";

    private static void enforceSingleReplica(ApicurioRegistry3 primary, Deployment deployment,
            boolean pushMode, boolean persistenceEnabled) {
        final int replicas = ofNullable(primary.getSpec())
                .map(ApicurioRegistry3Spec::getApp)
                .map(ComponentSpec::getReplicas)
                .orElse(1);

        final boolean autoscalingEnabled = ofNullable(primary.getSpec())
                .map(ApicurioRegistry3Spec::getApp)
                .map(ComponentSpec::getAutoscaling)
                .map(AutoscalingSpec::getEnabled)
                .orElse(false);

        final var validationManager = StatusManager.get(primary)
                .getConditionManager(ValidationErrorConditionManager.class);

        if (replicas > 1) {
            var error = pushMode ? ERROR_PUSH_MODE_MULTI_REPLICA : ERROR_PERSISTENCE_MULTI_REPLICA;
            validationManager.recordError(error);
            if (!validationManager.hadPreviousError(error)) {
                log.error(error);
            }
        }

        if (autoscalingEnabled) {
            var error = pushMode ? ERROR_PUSH_MODE_AUTOSCALING : ERROR_PERSISTENCE_AUTOSCALING;
            validationManager.recordError(error);
            if (!validationManager.hadPreviousError(error)) {
                log.error(error);
            }
        }

        deployment.getSpec().setReplicas(1);
        deployment.getSpec().setStrategy(new DeploymentStrategyBuilder()
                .withType("Recreate")
                .build());
    }

    public static boolean isEnabled(ApicurioRegistry3 primary) {
        return ofNullable(primary.getSpec())
                .map(ApicurioRegistry3Spec::getApp)
                .map(AppSpec::getStorage)
                .map(StorageSpec::getType)
                .map(type -> type == StorageType.GITOPS)
                .orElse(false);
    }

    public static boolean isPushMode(ApicurioRegistry3 primary) {
        return isEnabled(primary) && ofNullable(primary.getSpec())
                .map(ApicurioRegistry3Spec::getApp)
                .map(AppSpec::getStorage)
                .map(StorageSpec::getGitops)
                .map(GitOpsSpec::getMode)
                .map(mode -> mode == GitOpsMode.PUSH)
                .orElse(false);
    }

    private static boolean isPersistenceEnabled(GitOpsSpec gitOps) {
        return gitOps.getPersistence() != null;
    }

    /**
     * Whether persistence is configured, regardless of mode (push or pull) or whether the claim is
     * operator-managed or an {@code existingClaim}. A {@code ReadWriteOnce} claim can only be mounted
     * by one pod at a time either way, so this is what {@link ActivationConditions}'s HPA and
     * PodDisruptionBudget conditions need to check -- {@link #isOperatorManagedPersistentVolumeClaim}
     * is narrower (false for {@code existingClaim}) and isn't the right check for that.
     */
    public static boolean isPersistenceEnabled(ApicurioRegistry3 primary) {
        return isEnabled(primary) && ofNullable(primary.getSpec())
                .map(ApicurioRegistry3Spec::getApp)
                .map(AppSpec::getStorage)
                .map(StorageSpec::getGitops)
                .map(GitOpsSpec::getPersistence)
                .isPresent();
    }

    public static boolean isOperatorManagedPersistentVolumeClaim(ApicurioRegistry3 primary) {
        return isEnabled(primary) && ofNullable(primary.getSpec())
                .map(ApicurioRegistry3Spec::getApp)
                .map(AppSpec::getStorage)
                .map(StorageSpec::getGitops)
                .map(GitOpsSpec::getPersistence)
                .filter(persistence -> isBlank(persistence.getExistingClaim()))
                .isPresent();
    }

    /**
     * The volume's PersistentVolumeClaim name: the user's {@code existingClaim} if set, otherwise the
     * operator-managed claim's deterministic name, or {@code null} if persistence isn't configured at
     * all (the volume stays an emptyDir).
     */
    private static String getEffectivePersistentVolumeClaimName(ApicurioRegistry3 primary, GitOpsSpec gitOps) {
        var persistence = gitOps.getPersistence();
        if (persistence == null) {
            return null;
        }
        return !isBlank(persistence.getExistingClaim()) ? persistence.getExistingClaim()
                : getPersistentVolumeClaimName(primary);
    }

    public static String getPersistentVolumeClaimName(ApicurioRegistry3 primary) {
        return primary.getMetadata().getName() + "-gitops-repos";
    }

    public static String getSshServiceName(ApicurioRegistry3 primary) {
        return primary.getMetadata().getName() + "-gitops-ssh-service";
    }

    public static String getHmacSecretName(ApicurioRegistry3 primary) {
        return primary.getMetadata().getName() + "-gitops-validate-hmac";
    }
}
