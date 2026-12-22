package io.apicurio.registry.operator.feat;

import io.apicurio.registry.operator.api.v1.ApicurioRegistry3;
import io.apicurio.registry.operator.api.v1.ApicurioRegistry3Spec;
import io.apicurio.registry.operator.api.v1.spec.AppSpec;
import io.apicurio.registry.operator.api.v1.spec.KubernetesOpsSpec;
import io.apicurio.registry.operator.api.v1.spec.StorageSpec;
import io.apicurio.registry.operator.api.v1.spec.StorageType;
import io.apicurio.registry.operator.status.StatusManager;
import io.apicurio.registry.operator.status.ValidationErrorConditionManager;
import io.fabric8.kubernetes.api.model.EnvVar;
import io.fabric8.kubernetes.api.model.ObjectMeta;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.Optional;

import static io.apicurio.registry.operator.EnvironmentVariables.APICURIO_FEATURES_EXPERIMENTAL_ENABLED;
import static io.apicurio.registry.operator.EnvironmentVariables.APICURIO_KUBERNETESOPS_LABEL_REGISTRY_ID;
import static io.apicurio.registry.operator.EnvironmentVariables.APICURIO_KUBERNETESOPS_NAMESPACE;
import static io.apicurio.registry.operator.EnvironmentVariables.APICURIO_KUBERNETESOPS_WATCH_ENABLED;
import static io.apicurio.registry.operator.EnvironmentVariables.APICURIO_KUBERNETESOPS_WATCH_RECONNECT_DELAY;
import static io.apicurio.registry.operator.EnvironmentVariables.APICURIO_POLLING_STORAGE_ID;
import static io.apicurio.registry.operator.EnvironmentVariables.APICURIO_POLLING_STORAGE_POLL_PERIOD;
import static io.apicurio.registry.operator.EnvironmentVariables.APICURIO_STORAGE_KIND;
import static io.apicurio.registry.operator.resource.app.AppDeploymentResource.addEnvVar;
import static io.apicurio.registry.operator.utils.Utils.isBlank;
import static java.util.Optional.ofNullable;

public class KubernetesOps {

    private static final Logger log = LoggerFactory.getLogger(KubernetesOps.class);

    public static void configureKubernetesOps(ApicurioRegistry3 primary, Map<String, EnvVar> env) {
        if (isCrossNamespace(primary)) {
            recordCrossNamespaceError(primary);
            return;
        }

        ofNullable(primary.getSpec()).map(ApicurioRegistry3Spec::getApp).map(AppSpec::getStorage)
                .map(StorageSpec::getKubernetesops).ifPresent(k8sOps -> {

                    addEnvVar(env, APICURIO_STORAGE_KIND, "kubernetesops");
                    addEnvVar(env, APICURIO_FEATURES_EXPERIMENTAL_ENABLED, "true");

                    if (!isBlank(k8sOps.getRegistryId())) {
                        addEnvVar(env, APICURIO_POLLING_STORAGE_ID, k8sOps.getRegistryId());
                    }

                    if (!isBlank(k8sOps.getNamespace())) {
                        addEnvVar(env, APICURIO_KUBERNETESOPS_NAMESPACE, k8sOps.getNamespace());
                    }

                    if (!isBlank(k8sOps.getRefreshEvery())) {
                        addEnvVar(env, APICURIO_POLLING_STORAGE_POLL_PERIOD, k8sOps.getRefreshEvery());
                    }

                    if (!isBlank(k8sOps.getLabelRegistryId())) {
                        addEnvVar(env, APICURIO_KUBERNETESOPS_LABEL_REGISTRY_ID,
                                k8sOps.getLabelRegistryId());
                    }

                    if (k8sOps.getWatchEnabled() != null) {
                        addEnvVar(env, APICURIO_KUBERNETESOPS_WATCH_ENABLED,
                                k8sOps.getWatchEnabled().toString());
                    }

                    if (!isBlank(k8sOps.getWatchReconnectDelay())) {
                        addEnvVar(env, APICURIO_KUBERNETESOPS_WATCH_RECONNECT_DELAY,
                                k8sOps.getWatchReconnectDelay());
                    }

                    log.debug("KubernetesOps storage configured with registry ID: {}",
                            k8sOps.getRegistryId());
                });
    }

    /**
     * Check if KubernetesOps storage is enabled and valid (not targeting a foreign namespace)
     * for the given primary resource.
     */
    public static boolean isEnabled(ApicurioRegistry3 primary) {
        boolean configured = ofNullable(primary.getSpec())
                .map(ApicurioRegistry3Spec::getApp)
                .map(AppSpec::getStorage)
                .map(StorageSpec::getType)
                .map(type -> type == StorageType.KUBERNETESOPS)
                .orElse(false);
        return configured && !isCrossNamespace(primary);
    }

    /**
     * Check whether {@code spec.app.storage.kubernetesops.namespace} targets a namespace other than the
     * primary CR's own namespace.
     */
    public static boolean isCrossNamespace(ApicurioRegistry3 primary) {
        Optional<String> configuredNamespace = getConfiguredNamespace(primary);
        if (configuredNamespace.isEmpty()) {
            return false;
        }
        String primaryNamespace = ofNullable(primary.getMetadata())
                .map(ObjectMeta::getNamespace)
                .filter(ns -> !isBlank(ns))
                .orElse(null);
        return !configuredNamespace.get().equals(primaryNamespace);
    }

    /**
     * Record a validation error when {@code spec.app.storage.kubernetesops.namespace} targets a namespace
     * other than the CR's own namespace.
     */
    public static void recordCrossNamespaceError(ApicurioRegistry3 primary) {
        String configuredNamespace = getConfiguredNamespace(primary).orElse("");
        String primaryNamespace = ofNullable(primary.getMetadata())
                .map(ObjectMeta::getNamespace)
                .orElse("");
        log.warn("Rejecting cross-namespace KubernetesOps configuration on ApicurioRegistry3 '{}/{}': "
                + "spec.app.storage.kubernetesops.namespace '{}' does not match CR namespace '{}'.",
                primaryNamespace,
                ofNullable(primary.getMetadata()).map(ObjectMeta::getName).orElse(""),
                configuredNamespace,
                primaryNamespace);
        StatusManager.get(primary).getConditionManager(ValidationErrorConditionManager.class)
                .recordError("Field `spec.app.storage.kubernetesops.namespace` ('%s') must match "
                        + "the ApicurioRegistry3 CR's own namespace ('%s') or be omitted. "
                        + "Cross-namespace ConfigMap watching is not supported.",
                        configuredNamespace, primaryNamespace);
    }

    /**
     * Get the namespace for KubernetesOps RBAC resources. Always returns the primary CR's own namespace;
     * cross-namespace RBAC grants are not supported.
     */
    public static String getNamespace(ApicurioRegistry3 primary) {
        return primary.getMetadata().getNamespace();
    }

    private static Optional<String> getConfiguredNamespace(ApicurioRegistry3 primary) {
        return ofNullable(primary.getSpec())
                .map(ApicurioRegistry3Spec::getApp)
                .map(AppSpec::getStorage)
                .map(StorageSpec::getKubernetesops)
                .map(KubernetesOpsSpec::getNamespace)
                .filter(ns -> !isBlank(ns));
    }

    /**
     * Get the service account name for the KubernetesOps storage.
     */
    public static String getServiceAccountName(ApicurioRegistry3 primary) {
        return primary.getMetadata().getName() + "-kubeops";
    }

    /**
     * Get the role name for the KubernetesOps storage.
     */
    public static String getRoleName(ApicurioRegistry3 primary) {
        return primary.getMetadata().getName() + "-kubeops";
    }

    /**
     * Get the role binding name for the KubernetesOps storage.
     */
    public static String getRoleBindingName(ApicurioRegistry3 primary) {
        return primary.getMetadata().getName() + "-kubeops";
    }
}
