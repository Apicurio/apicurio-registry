package io.apicurio.registry.operator.feat;

import io.apicurio.registry.operator.Configuration;
import io.apicurio.registry.operator.api.v1.ApicurioRegistry3;
import io.apicurio.registry.operator.api.v1.ApicurioRegistry3Spec;
import io.apicurio.registry.operator.api.v1.spec.ConsolePluginSpec;
import io.apicurio.registry.operator.api.v1.status.ConditionConstants;
import io.apicurio.registry.operator.api.v1.status.ConditionStatus;
import io.apicurio.registry.operator.status.StatusManager;
import io.apicurio.registry.operator.status.ValidationErrorConditionManager;
import io.fabric8.kubernetes.api.model.APIGroupBuilder;
import io.fabric8.kubernetes.api.model.APIGroupListBuilder;
import io.fabric8.kubernetes.api.model.GenericKubernetesResource;
import io.fabric8.kubernetes.api.model.GenericKubernetesResourceBuilder;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.dsl.MixedOperation;
import io.fabric8.kubernetes.client.dsl.Resource;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

@ResourceLock(Resources.SYSTEM_PROPERTIES)
public class ConsolePluginManagerTest {

    private static final String PROP_ENABLED = "apicurio.operator.console-plugin.enabled";
    private static final String PROP_ALLOWED_NS = "apicurio.operator.console-plugin.allowed-namespaces";
    private static final String PROP_IMAGE = "registry.console-plugin.image";

    private final List<ApicurioRegistry3> createdResources = new ArrayList<>();

    @BeforeEach
    void setUp() {
        ConsolePluginManager.resetOpenShiftDetection();
        clearProperties();
    }

    @AfterEach
    void tearDown() {
        clearProperties();
        ConsolePluginManager.resetOpenShiftDetection();
        createdResources.forEach(StatusManager::clean);
        createdResources.clear();
    }

    private void clearProperties() {
        System.clearProperty(PROP_ENABLED);
        System.clearProperty(PROP_ALLOWED_NS);
        System.clearProperty(PROP_IMAGE);
    }

    @Test
    void testDisabledByDefaultRejectsTenantCRWithoutTouchingCluster() {
        System.setProperty(PROP_IMAGE, "quay.io/apicurio/apicurio-registry-console-plugin:latest");
        var cr = registry("my-registry", "tenant-ns", true);
        var clientCalls = new AtomicInteger(0);
        var client = countingClient(clientCalls);

        assertThat(Configuration.isConsolePluginEnabled()).isFalse();
        assertThat(ConsolePluginManager.isEnabled(cr)).isFalse();

        ConsolePluginManager.reconcileConsolePluginCR(client, cr);

        assertThat(clientCalls.get()).isEqualTo(0);
        var validation = StatusManager.get(cr).getConditionManager(ValidationErrorConditionManager.class);
        assertThat(validation.hasErrors()).isTrue();
        var updated = StatusManager.get(cr).applyStatus(cr, emptyContext());
        var cond = updated.getStatus().getConditions().stream()
                .filter(c -> ConditionConstants.TYPE_VALIDATION_ERROR.equals(c.getType()))
                .findFirst().orElseThrow();
        assertThat(cond.getStatus()).isEqualTo(ConditionStatus.TRUE);
        assertThat(cond.getMessage()).contains("apicurio.operator.console-plugin.enabled");
    }

    @Test
    void testRejectedOutsideAllowedNamespace() {
        System.setProperty(PROP_ENABLED, "true");
        System.setProperty(PROP_ALLOWED_NS, "operator-ns");
        System.setProperty(PROP_IMAGE, "quay.io/apicurio/apicurio-registry-console-plugin:latest");

        var cr = registry("my-registry", "tenant-ns", true);
        var clientCalls = new AtomicInteger(0);
        var client = countingClient(clientCalls);

        assertThat(ConsolePluginManager.isAllowed(cr)).isFalse();
        assertThat(ConsolePluginManager.isEnabled(cr)).isFalse();

        ConsolePluginManager.reconcileConsolePluginCR(client, cr);
        ConsolePluginManager.deleteConsolePluginCR(client, cr);

        assertThat(clientCalls.get()).isEqualTo(0);
        var updated = StatusManager.get(cr).applyStatus(cr, emptyContext());
        var cond = updated.getStatus().getConditions().stream()
                .filter(c -> ConditionConstants.TYPE_VALIDATION_ERROR.equals(c.getType()))
                .findFirst().orElseThrow();
        assertThat(cond.getStatus()).isEqualTo(ConditionStatus.TRUE);
        assertThat(cond.getMessage()).contains("tenant-ns");
    }

    @Test
    void testWildcardInAllowedNamespacesIsIgnored() {
        System.setProperty(PROP_ENABLED, "true");
        System.setProperty(PROP_ALLOWED_NS, "*");
        System.setProperty(PROP_IMAGE, "quay.io/apicurio/apicurio-registry-console-plugin:latest");

        var cr = registry("my-registry", "tenant-ns", true);
        assertThat(Configuration.getConsolePluginAllowedNamespaces()).isEmpty();
        assertThat(ConsolePluginManager.isAllowed(cr)).isFalse();
        assertThat(ConsolePluginManager.isEnabled(cr)).isFalse();
    }

    @Test
    void testAllowedNamespaceCreatesConsolePlugin() {
        System.setProperty(PROP_ENABLED, "true");
        System.setProperty(PROP_ALLOWED_NS, "operator-ns, admin-ns");
        System.setProperty(PROP_IMAGE, "quay.io/apicurio/apicurio-registry-console-plugin:latest");

        var cr = registry("my-registry", "admin-ns", true);
        var created = new AtomicReference<GenericKubernetesResource>();
        var client = openShiftClient(null, created, null, null, null);

        assertThat(ConsolePluginManager.isAllowed(cr)).isTrue();
        assertThat(ConsolePluginManager.isEnabled(cr)).isTrue();

        ConsolePluginManager.reconcileConsolePluginCR(client, cr);

        assertThat(created.get()).isNotNull();
        assertThat(created.get().getMetadata().getName()).isEqualTo("admin-ns-my-registry-console-plugin");
        assertThat(ConsolePluginManager.belongsTo(created.get(), cr)).isTrue();
        assertThat(StatusManager.get(cr).getConditionManager(ValidationErrorConditionManager.class).hasErrors())
                .isFalse();
    }

    @Test
    void testReconcileFailureSurfacedAsOperatorErrorCondition() {
        System.setProperty(PROP_ENABLED, "true");
        System.setProperty(PROP_ALLOWED_NS, "operator-ns");
        System.setProperty(PROP_IMAGE, "quay.io/apicurio/apicurio-registry-console-plugin:latest");

        var cr = registry("my-registry", "operator-ns", true);
        var forbidden = new KubernetesClientException(
                "consoleplugins.console.openshift.io is forbidden",
                403,
                new StatusBuilder().withCode(403).withReason("Forbidden").withMessage("forbidden").build());
        var client = openShiftClient(null, null, null, null, forbidden);

        ConsolePluginManager.reconcileConsolePluginCR(client, cr);

        var updated = StatusManager.get(cr).applyStatus(cr, emptyContext());
        var errorCondition = updated.getStatus().getConditions().stream()
                .filter(c -> ConditionConstants.TYPE_OPERATOR_ERROR.equals(c.getType()))
                .findFirst().orElseThrow();
        assertThat(errorCondition.getStatus()).isEqualTo(ConditionStatus.TRUE);
        assertThat(errorCondition.getReason()).isEqualTo("KubernetesClientException");
        assertThat(errorCondition.getMessage()).contains("forbidden");
    }

    @Test
    void testRefusesToOverwriteOrDeleteForeignConsolePlugin() {
        System.setProperty(PROP_ENABLED, "true");
        System.setProperty(PROP_ALLOWED_NS, "admin-a,admin-b");
        System.setProperty(PROP_IMAGE, "quay.io/apicurio/apicurio-registry-console-plugin:latest");

        var crInB = registry("shared", "admin-b", true);
        var existingOwnedByA = new GenericKubernetesResourceBuilder()
                .withApiVersion("console.openshift.io/v1")
                .withKind("ConsolePlugin")
                .withNewMetadata().withName("admin-b-shared-console-plugin").withResourceVersion("42").endMetadata()
                .build();
        existingOwnedByA.setAdditionalProperties(Map.of(
                "spec", Map.of(
                        "backend", Map.of(
                                "type", "Service",
                                "service", Map.of(
                                        "name", "shared-console-plugin-service",
                                        "namespace", "admin-a")))));

        var updatedRef = new AtomicReference<GenericKubernetesResource>();
        var deletedCount = new AtomicInteger(0);
        var client = openShiftClient(existingOwnedByA, null, updatedRef, deletedCount, null);

        ConsolePluginManager.reconcileConsolePluginCR(client, crInB);
        assertThat(updatedRef.get()).isNull();
        assertThat(StatusManager.get(crInB).getConditionManager(ValidationErrorConditionManager.class).hasErrors())
                .isTrue();

        ConsolePluginManager.deleteConsolePluginCR(client, crInB);
        assertThat(deletedCount.get()).isEqualTo(0);
    }

    @Test
    void testSpecDisabledDoesNotRecordValidationErrorOrTouchCluster() {
        var cr = registry("my-registry", "tenant-ns", false);
        var clientCalls = new AtomicInteger(0);
        var client = countingClient(clientCalls);

        ConsolePluginManager.reconcileConsolePluginCR(client, cr);

        assertThat(clientCalls.get()).isEqualTo(0);
        assertThat(StatusManager.get(cr).getConditionManager(ValidationErrorConditionManager.class).hasErrors())
                .isFalse();
    }

    private ApicurioRegistry3 registry(String name, String namespace, boolean consolePluginEnabled) {
        var cr = new ApicurioRegistry3();
        cr.setMetadata(new ObjectMetaBuilder().withName(name).withNamespace(namespace).build());
        var spec = new ApicurioRegistry3Spec();
        spec.setConsolePlugin(ConsolePluginSpec.builder().enabled(consolePluginEnabled).build());
        cr.setSpec(spec);
        createdResources.add(cr);
        return cr;
    }

    private KubernetesClient countingClient(AtomicInteger callCounter) {
        return (KubernetesClient) Proxy.newProxyInstance(
                KubernetesClient.class.getClassLoader(),
                new Class<?>[]{KubernetesClient.class},
                (proxy, method, args) -> {
                    callCounter.incrementAndGet();
                    return null;
                });
    }

    @SuppressWarnings("unchecked")
    private KubernetesClient openShiftClient(
            GenericKubernetesResource existing,
            AtomicReference<GenericKubernetesResource> createdRef,
            AtomicReference<GenericKubernetesResource> updatedRef,
            AtomicInteger deleteCounter,
            RuntimeException throwOnGet) {
        var apiGroups = new APIGroupListBuilder()
                .withGroups(new APIGroupBuilder().withName("console.openshift.io").build())
                .build();

        MixedOperation<GenericKubernetesResource, ?, Resource<GenericKubernetesResource>> opProxy =
                (MixedOperation<GenericKubernetesResource, ?, Resource<GenericKubernetesResource>>) Proxy.newProxyInstance(
                        MixedOperation.class.getClassLoader(),
                        new Class<?>[]{MixedOperation.class},
                        (proxy, method, args) -> {
                            if ("withName".equals(method.getName())) {
                                var requestedName = (String) args[0];
                                return (Resource<GenericKubernetesResource>) Proxy.newProxyInstance(
                                        Resource.class.getClassLoader(),
                                        new Class<?>[]{Resource.class},
                                        (rProxy, rMethod, rArgs) -> switch (rMethod.getName()) {
                                            case "get" -> {
                                                if (throwOnGet != null) {
                                                    throw throwOnGet;
                                                }
                                                yield (existing != null
                                                        && requestedName.equals(existing.getMetadata().getName()))
                                                        ? existing
                                                        : null;
                                            }
                                            case "delete" -> {
                                                if (deleteCounter != null) {
                                                    deleteCounter.incrementAndGet();
                                                }
                                                yield List.of();
                                            }
                                            default -> null;
                                        });
                            }
                            if ("resource".equals(method.getName())) {
                                var item = (GenericKubernetesResource) args[0];
                                return Proxy.newProxyInstance(
                                        Resource.class.getClassLoader(),
                                        new Class<?>[]{Resource.class},
                                        (rProxy, rMethod, rArgs) -> {
                                            if ("create".equals(rMethod.getName())) {
                                                if (createdRef != null) {
                                                    createdRef.set(item);
                                                }
                                                return item;
                                            }
                                            if ("update".equals(rMethod.getName())) {
                                                if (updatedRef != null) {
                                                    updatedRef.set(item);
                                                }
                                                return item;
                                            }
                                            return null;
                                        });
                            }
                            return null;
                        });

        return (KubernetesClient) Proxy.newProxyInstance(
                KubernetesClient.class.getClassLoader(),
                new Class<?>[]{KubernetesClient.class},
                (proxy, method, args) -> {
                    if ("getApiGroups".equals(method.getName())) {
                        return apiGroups;
                    }
                    if ("genericKubernetesResources".equals(method.getName())) {
                        return opProxy;
                    }
                    return null;
                });
    }

    @SuppressWarnings("unchecked")
    private Context<ApicurioRegistry3> emptyContext() {
        return (Context<ApicurioRegistry3>) Proxy.newProxyInstance(
                Context.class.getClassLoader(),
                new Class<?>[]{Context.class},
                (proxy, method, args) -> "getSecondaryResources".equals(method.getName()) ? Set.of() : null);
    }
}
