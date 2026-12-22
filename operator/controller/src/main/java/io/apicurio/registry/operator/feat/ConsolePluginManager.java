package io.apicurio.registry.operator.feat;

import io.apicurio.registry.operator.Configuration;
import io.apicurio.registry.operator.api.v1.ApicurioRegistry3;
import io.apicurio.registry.operator.api.v1.ApicurioRegistry3Spec;
import io.apicurio.registry.operator.api.v1.spec.ConsolePluginSpec;
import io.apicurio.registry.operator.status.OperatorErrorConditionManager;
import io.apicurio.registry.operator.status.StatusManager;
import io.apicurio.registry.operator.status.ValidationErrorConditionManager;
import io.fabric8.kubernetes.api.model.GenericKubernetesResource;
import io.fabric8.kubernetes.api.model.GenericKubernetesResourceBuilder;
import io.fabric8.kubernetes.api.model.ObjectMeta;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.dsl.base.CustomResourceDefinitionContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static io.apicurio.registry.operator.resource.ResourceFactory.COMPONENT_CONSOLE_PLUGIN;
import static io.apicurio.registry.operator.resource.ResourceFactory.RESOURCE_TYPE_SERVICE;
import static io.apicurio.registry.operator.utils.Utils.isBlank;
import static java.util.Optional.ofNullable;

public class ConsolePluginManager {

    private static final Logger log = LoggerFactory.getLogger(ConsolePluginManager.class);

    private static final String CONSOLE_PLUGIN_API_GROUP = "console.openshift.io";
    private static final String CONSOLE_PLUGIN_API_VERSION = "v1";
    private static final String CONSOLE_PLUGIN_KIND = "ConsolePlugin";
    private static final String CONSOLE_PLUGIN_PLURAL = "consoleplugins";
    private static final String SERVICE = "service";
    private static final String NAMESPACE = "namespace";

    private static final AtomicBoolean openshiftDetected = new AtomicBoolean(false);
    private static volatile boolean detectionDone = false;

    private ConsolePluginManager() {
    }

    /**
     * The {@code ConsolePlugin} custom resource is cluster-scoped, unlike the primary
     * {@code ApicurioRegistry3} resource and the other (namespaced) resources the operator manages.
     * The namespace must therefore be included in the name to keep it unique across CRs that share the
     * same name in different namespaces.
     */
    public static String getPluginName(ApicurioRegistry3 primary) {
        return primary.getMetadata().getNamespace() + "-" + primary.getMetadata().getName()
                + "-console-plugin";
    }

    public static boolean isOpenShift(KubernetesClient client) {
        if (!detectionDone) {
            synchronized (ConsolePluginManager.class) {
                if (!detectionDone) {
                    try {
                        var groups = client.getApiGroups();
                        openshiftDetected.set(groups != null && groups.getGroups().stream()
                                .anyMatch(g -> CONSOLE_PLUGIN_API_GROUP.equals(g.getName())));
                    } catch (Exception e) {
                        log.warn("Failed to detect OpenShift API, assuming plain Kubernetes", e);
                        openshiftDetected.set(false);
                    }
                    detectionDone = true;
                    log.info("OpenShift ConsolePlugin API detected: {}", openshiftDetected.get());
                }
            }
        }
        return openshiftDetected.get();
    }

    static void resetOpenShiftDetection() {
        synchronized (ConsolePluginManager.class) {
            detectionDone = false;
            openshiftDetected.set(false);
        }
    }

    public static boolean isSpecEnabled(ApicurioRegistry3 primary) {
        return ofNullable(primary.getSpec()).map(ApicurioRegistry3Spec::getConsolePlugin)
                .map(ConsolePluginSpec::getEnabled).orElse(Boolean.FALSE);
    }

    public static boolean isNamespaceAllowed(ApicurioRegistry3 primary) {
        String namespace = ofNullable(primary.getMetadata())
                .map(ObjectMeta::getNamespace)
                .orElse(null);
        return !isBlank(namespace)
                && Configuration.getConsolePluginAllowedNamespaces().contains(namespace);
    }

    public static boolean isAllowed(ApicurioRegistry3 primary) {
        return Configuration.isConsolePluginEnabled() && isNamespaceAllowed(primary);
    }

    public static boolean isEnabled(ApicurioRegistry3 primary) {
        return isSpecEnabled(primary)
                && isAllowed(primary)
                && Configuration.getConsolePluginImage().isPresent();
    }

    public static void reconcileConsolePluginCR(KubernetesClient client, ApicurioRegistry3 primary) {
        if (!isSpecEnabled(primary)) {
            if (isAllowed(primary)) {
                deleteConsolePluginCR(client, primary);
            }
            return;
        }

        if (!Configuration.isConsolePluginEnabled()) {
            log.warn("Rejecting ConsolePlugin reconciliation for ApicurioRegistry3 '{}/{}': "
                    + "console plugin management is disabled in operator configuration.",
                    ofNullable(primary.getMetadata()).map(ObjectMeta::getNamespace).orElse(""),
                    ofNullable(primary.getMetadata()).map(ObjectMeta::getName).orElse(""));
            StatusManager.get(primary).getConditionManager(ValidationErrorConditionManager.class)
                    .recordError("Field `spec.consolePlugin.enabled` is set to true, but OpenShift "
                            + "ConsolePlugin management is disabled in operator configuration "
                            + "(`apicurio.operator.console-plugin.enabled` is false).");
            return;
        }

        if (!isNamespaceAllowed(primary)) {
            String namespace = ofNullable(primary.getMetadata()).map(ObjectMeta::getNamespace).orElse("");
            log.warn("Rejecting ConsolePlugin reconciliation for ApicurioRegistry3 '{}/{}': "
                    + "namespace '{}' is not permitted to manage cluster-scoped ConsolePlugin resources.",
                    namespace,
                    ofNullable(primary.getMetadata()).map(ObjectMeta::getName).orElse(""),
                    namespace);
            StatusManager.get(primary).getConditionManager(ValidationErrorConditionManager.class)
                    .recordError("Field `spec.consolePlugin.enabled` is not permitted for "
                            + "ApicurioRegistry3 in namespace '%s'. Cluster-scoped ConsolePlugin "
                            + "management is restricted to admin-allowed namespaces configured on the operator.",
                            namespace);
            return;
        }

        if (Configuration.getConsolePluginImage().isEmpty()) {
            log.warn("Rejecting ConsolePlugin reconciliation for ApicurioRegistry3 '{}/{}': "
                    + "no console plugin image is configured.",
                    ofNullable(primary.getMetadata()).map(ObjectMeta::getNamespace).orElse(""),
                    ofNullable(primary.getMetadata()).map(ObjectMeta::getName).orElse(""));
            StatusManager.get(primary).getConditionManager(ValidationErrorConditionManager.class)
                    .recordError("Field `spec.consolePlugin.enabled` is set to true, but no console "
                            + "plugin image is configured on the operator.");
            return;
        }

        if (!isOpenShift(client)) {
            return;
        }

        var crdContext = newCrdContext();
        deleteLegacyPluginCR(client, primary, crdContext);

        var pluginName = getPluginName(primary);
        var serviceName = getServiceName(primary);
        var namespace = primary.getMetadata().getNamespace();

        var desired = new GenericKubernetesResourceBuilder()
                .withApiVersion(CONSOLE_PLUGIN_API_GROUP + "/" + CONSOLE_PLUGIN_API_VERSION)
                .withKind(CONSOLE_PLUGIN_KIND)
                .withNewMetadata()
                .withName(pluginName)
                .endMetadata()
                .build();

        desired.setAdditionalProperties(Map.of(
                "spec", Map.of(
                        "displayName", "Apicurio Registry",
                        "backend", Map.of(
                                "type", "Service",
                                SERVICE, Map.of(
                                        "name", serviceName,
                                        NAMESPACE, namespace,
                                        "port", 9443,
                                        "basePath", "/"
                                )
                        ),
                        "proxy", List.of(Map.of(
                                "alias", "registry-api",
                                "authorization", "UserToken",
                                "endpoint", Map.of(
                                        "type", "Service",
                                        SERVICE, Map.of(
                                                "name", serviceName,
                                                NAMESPACE, namespace,
                                                "port", 9443
                                        )
                                )
                        ))
                )
        ));

        try {
            var existing = client.genericKubernetesResources(crdContext)
                    .withName(pluginName)
                    .get();

            if (existing == null) {
                client.genericKubernetesResources(crdContext)
                        .resource(desired)
                        .create();
                log.info("Created ConsolePlugin CR: {}", pluginName);
            } else if (!belongsTo(existing, primary)) {
                log.warn("Refusing to overwrite ConsolePlugin CR '{}' because it does not belong to "
                        + "ApicurioRegistry3 '{}/{}'.", pluginName, namespace,
                        primary.getMetadata().getName());
                StatusManager.get(primary).getConditionManager(ValidationErrorConditionManager.class)
                        .recordError("Cluster-scoped ConsolePlugin '%s' already exists and belongs "
                                + "to a different ApicurioRegistry3 resource.", pluginName);
            } else {
                desired.getMetadata().setResourceVersion(existing.getMetadata().getResourceVersion());
                client.genericKubernetesResources(crdContext)
                        .resource(desired)
                        .update();
                log.debug("Updated ConsolePlugin CR: {}", pluginName);
            }
        } catch (Exception e) {
            log.warn("Failed to reconcile ConsolePlugin CR {}", pluginName, e);
            StatusManager.get(primary).getConditionManager(OperatorErrorConditionManager.class)
                    .recordException(e);
        }
    }

    public static void deleteConsolePluginCR(KubernetesClient client, ApicurioRegistry3 primary) {
        if (!isAllowed(primary) || !isOpenShift(client)) {
            return;
        }
        var crdContext = newCrdContext();
        deleteLegacyPluginCR(client, primary, crdContext);

        var pluginName = getPluginName(primary);
        try {
            var existing = client.genericKubernetesResources(crdContext)
                    .withName(pluginName)
                    .get();

            if (existing != null && belongsTo(existing, primary)) {
                client.genericKubernetesResources(crdContext)
                        .withName(pluginName)
                        .delete();
                log.info("Deleted ConsolePlugin CR: {}", pluginName);
            }
        } catch (Exception e) {
            log.warn("Failed to delete ConsolePlugin CR {}", pluginName, e);
        }
    }

    private static String getServiceName(ApicurioRegistry3 primary) {
        return primary.getMetadata().getName() + "-" + COMPONENT_CONSOLE_PLUGIN + "-" + RESOURCE_TYPE_SERVICE;
    }

    private static CustomResourceDefinitionContext newCrdContext() {
        return new CustomResourceDefinitionContext.Builder()
                .withGroup(CONSOLE_PLUGIN_API_GROUP)
                .withVersion(CONSOLE_PLUGIN_API_VERSION)
                .withPlural(CONSOLE_PLUGIN_PLURAL)
                .withScope("Cluster")
                .build();
    }

    /**
     * The {@code ConsolePlugin} name used before it was scoped by namespace (see {@link #getPluginName}).
     */
    public static String getLegacyPluginName(ApicurioRegistry3 primary) {
        return primary.getMetadata().getName() + "-console-plugin";
    }

    /**
     * Before the plugin name was scoped by namespace, {@code ConsolePlugin} objects were named
     * {@code <cr-name>-console-plugin}. Clean up any such object left over from before the upgrade so
     * it doesn't stay orphaned on the cluster (it has no owner-reference GC, since the cluster-scoped
     * {@code ConsolePlugin} can't be owned by the namespaced {@code ApicurioRegistry3} CR) pointing at a
     * stale service alongside the new namespace-scoped one.
     * <p>
     * The lookup is by name only, and {@code getLegacyPluginName(primary)} can coincide with
     * {@code getPluginName(other)} for an unrelated CR {@code other} (e.g. a namespace literally named
     * like {@code primary}'s CR name). {@link #belongsTo} guards against deleting that CR's
     * already-migrated, namespace-scoped {@code ConsolePlugin} in that case.
     */
    private static void deleteLegacyPluginCR(KubernetesClient client, ApicurioRegistry3 primary,
            CustomResourceDefinitionContext crdContext) {
        var legacyName = getLegacyPluginName(primary);
        try {
            var legacy = client.genericKubernetesResources(crdContext)
                    .withName(legacyName)
                    .get();

            if (legacy != null && belongsTo(legacy, primary)) {
                client.genericKubernetesResources(crdContext)
                        .withName(legacyName)
                        .delete();
                log.info("Deleted legacy ConsolePlugin CR: {}", legacyName);
            }
        } catch (Exception e) {
            log.warn("Failed to delete legacy ConsolePlugin CR {}", legacyName, e);
        }
    }

    /**
     * Checks that {@code plugin}'s backend service reference points at {@code primary}'s own
     * console-plugin service, before an operation deletes or overwrites it based on a name lookup alone.
     */
    @SuppressWarnings("unchecked")
    static boolean belongsTo(GenericKubernetesResource plugin, ApicurioRegistry3 primary) {
        var spec = (Map<String, Object>) plugin.getAdditionalProperties().get("spec");
        var backend = spec == null ? null : (Map<String, Object>) spec.get("backend");
        var service = backend == null ? null : (Map<String, Object>) backend.get(SERVICE);
        if (service == null) {
            return false;
        }
        return getServiceName(primary).equals(service.get("name"))
                && primary.getMetadata().getNamespace().equals(service.get(NAMESPACE));
    }
}
