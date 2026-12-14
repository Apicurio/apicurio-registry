package io.apicurio.registry.operator.unit;

import io.apicurio.registry.operator.EnvironmentVariables;
import io.apicurio.registry.operator.api.v1.ApicurioRegistry3;
import io.apicurio.registry.operator.api.v1.status.ConditionStatus;
import io.apicurio.registry.operator.feat.KubernetesOps;
import io.apicurio.registry.operator.resource.ResourceFactory;
import io.apicurio.registry.operator.status.StatusManager;
import io.apicurio.registry.operator.status.ValidationErrorConditionManager;
import io.fabric8.kubernetes.api.model.EnvVar;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

public class KubernetesOpsTest {

    private static final ClassLoader CLASS_LOADER = KubernetesOpsTest.class.getClassLoader();

    @Test
    public void testBasicConfiguration() {
        var registry = deserialize("k8s/examples/kubernetesops/example-basic.yaml");
        var envVars = new LinkedHashMap<String, EnvVar>();

        KubernetesOps.configureKubernetesOps(registry, envVars);

        assertThat(envVars).containsKey(EnvironmentVariables.APICURIO_STORAGE_KIND);
        assertThat(envVars.get(EnvironmentVariables.APICURIO_STORAGE_KIND).getValue())
                .isEqualTo("kubernetesops");

        assertThat(envVars).containsKey(EnvironmentVariables.APICURIO_FEATURES_EXPERIMENTAL_ENABLED);
        assertThat(envVars.get(EnvironmentVariables.APICURIO_FEATURES_EXPERIMENTAL_ENABLED).getValue())
                .isEqualTo("true");

        assertThat(envVars).containsKey(EnvironmentVariables.APICURIO_POLLING_STORAGE_ID);
        assertThat(envVars.get(EnvironmentVariables.APICURIO_POLLING_STORAGE_ID).getValue())
                .isEqualTo("my-registry");

        assertThat(envVars).containsKey(EnvironmentVariables.APICURIO_KUBERNETESOPS_NAMESPACE);
        assertThat(envVars.get(EnvironmentVariables.APICURIO_KUBERNETESOPS_NAMESPACE).getValue())
                .isEqualTo("apicurio");
    }

    @Test
    public void testFullConfiguration() {
        var registry = deserialize("k8s/examples/kubernetesops/example-full.yaml");
        var envVars = new LinkedHashMap<String, EnvVar>();

        KubernetesOps.configureKubernetesOps(registry, envVars);

        assertThat(envVars.get(EnvironmentVariables.APICURIO_STORAGE_KIND).getValue())
                .isEqualTo("kubernetesops");
        assertThat(envVars.get(EnvironmentVariables.APICURIO_FEATURES_EXPERIMENTAL_ENABLED).getValue())
                .isEqualTo("true");
        assertThat(envVars.get(EnvironmentVariables.APICURIO_POLLING_STORAGE_ID).getValue())
                .isEqualTo("my-registry");
        assertThat(envVars.get(EnvironmentVariables.APICURIO_KUBERNETESOPS_NAMESPACE).getValue())
                .isEqualTo("apicurio");
        assertThat(envVars.get(EnvironmentVariables.APICURIO_POLLING_STORAGE_POLL_PERIOD).getValue())
                .isEqualTo("10s");
        assertThat(envVars.get(EnvironmentVariables.APICURIO_KUBERNETESOPS_LABEL_REGISTRY_ID).getValue())
                .isEqualTo("custom.label/registry");
        assertThat(envVars.get(EnvironmentVariables.APICURIO_KUBERNETESOPS_WATCH_ENABLED).getValue())
                .isEqualTo("false");
        assertThat(envVars.get(EnvironmentVariables.APICURIO_KUBERNETESOPS_WATCH_RECONNECT_DELAY).getValue())
                .isEqualTo("5s");
    }

    @Test
    public void testMinimalConfiguration() {
        var registry = deserialize("k8s/examples/kubernetesops/example-minimal.yaml");
        var envVars = new LinkedHashMap<String, EnvVar>();

        KubernetesOps.configureKubernetesOps(registry, envVars);

        assertThat(envVars.get(EnvironmentVariables.APICURIO_STORAGE_KIND).getValue())
                .isEqualTo("kubernetesops");
        assertThat(envVars.get(EnvironmentVariables.APICURIO_FEATURES_EXPERIMENTAL_ENABLED).getValue())
                .isEqualTo("true");
        assertThat(envVars.get(EnvironmentVariables.APICURIO_POLLING_STORAGE_ID).getValue())
                .isEqualTo("my-registry");

        // Optional fields should not be set
        assertThat(envVars).doesNotContainKey(EnvironmentVariables.APICURIO_KUBERNETESOPS_NAMESPACE);
        assertThat(envVars).doesNotContainKey(EnvironmentVariables.APICURIO_POLLING_STORAGE_POLL_PERIOD);
        assertThat(envVars).doesNotContainKey(EnvironmentVariables.APICURIO_KUBERNETESOPS_LABEL_REGISTRY_ID);
        assertThat(envVars).doesNotContainKey(EnvironmentVariables.APICURIO_KUBERNETESOPS_WATCH_ENABLED);
        assertThat(envVars).doesNotContainKey(EnvironmentVariables.APICURIO_KUBERNETESOPS_WATCH_RECONNECT_DELAY);
    }

    @Test
    public void testNoKubernetesOpsSpec() {
        var registry = deserialize("k8s/examples/simple.apicurioregistry3.yaml");
        var envVars = new LinkedHashMap<String, EnvVar>();

        KubernetesOps.configureKubernetesOps(registry, envVars);

        // No env vars should be set for a non-kubernetesops registry
        assertThat(envVars).isEmpty();
    }

    @Test
    void testIsEnabled() {
        var registry = deserialize("k8s/examples/kubernetesops/example-default.yaml");
        assertThat(KubernetesOps.isEnabled(registry)).isTrue();
    }

    @Test
    void testIsNotEnabledForSimpleCR() {
        var registry = deserialize("k8s/examples/simple.apicurioregistry3.yaml");
        assertThat(KubernetesOps.isEnabled(registry)).isFalse();
    }

    @Test
    void testServiceAccountName() {
        var registry = deserialize("k8s/examples/kubernetesops/example-default.yaml");
        assertThat(KubernetesOps.getServiceAccountName(registry)).isEqualTo("my-registry-kubeops");
    }

    @Test
    void testRoleName() {
        var registry = deserialize("k8s/examples/kubernetesops/example-default.yaml");
        assertThat(KubernetesOps.getRoleName(registry)).isEqualTo("my-registry-kubeops");
    }

    @Test
    void testRoleBindingName() {
        var registry = deserialize("k8s/examples/kubernetesops/example-default.yaml");
        assertThat(KubernetesOps.getRoleBindingName(registry)).isEqualTo("my-registry-kubeops");
    }

    @Test
    void testNamespaceDefaultsToPrimaryNamespace() {
        var registry = deserialize("k8s/examples/kubernetesops/example-default.yaml");
        assertThat(KubernetesOps.getNamespace(registry)).isEqualTo("test-ns");
        assertThat(KubernetesOps.isCrossNamespace(registry)).isFalse();
        assertThat(KubernetesOps.isEnabled(registry)).isTrue();
    }

    @Test
    void testSameNamespaceExplicitlyConfigured() {
        var registry = deserialize("k8s/examples/kubernetesops/example-basic.yaml");
        try {
            var envVars = new LinkedHashMap<String, EnvVar>();
            KubernetesOps.configureKubernetesOps(registry, envVars);

            assertThat(KubernetesOps.isCrossNamespace(registry)).isFalse();
            assertThat(KubernetesOps.isEnabled(registry)).isTrue();
            assertThat(KubernetesOps.getNamespace(registry)).isEqualTo("apicurio");
            assertThat(envVars.get(EnvironmentVariables.APICURIO_KUBERNETESOPS_NAMESPACE).getValue())
                    .isEqualTo("apicurio");
            assertThat(StatusManager.get(registry)
                    .getConditionManager(ValidationErrorConditionManager.class).hasErrors()).isFalse();
        } finally {
            StatusManager.clean(registry);
        }
    }

    @Test
    void testCrossNamespaceRejected() {
        var registry = deserialize("k8s/examples/kubernetesops/example-custom-namespace.yaml");
        try {
            assertThat(KubernetesOps.isCrossNamespace(registry)).isTrue();
            assertThat(KubernetesOps.isEnabled(registry)).isFalse();
            assertThat(KubernetesOps.getNamespace(registry)).isEqualTo("test-ns");

            var envVars = new LinkedHashMap<String, EnvVar>();
            KubernetesOps.configureKubernetesOps(registry, envVars);

            assertThat(envVars).isEmpty();
            var validationManager = StatusManager.get(registry)
                    .getConditionManager(ValidationErrorConditionManager.class);
            assertThat(validationManager.hasErrors()).isTrue();

            var updated = StatusManager.get(registry).applyStatus(registry, emptyContext());
            var validationCondition = updated.getStatus().getConditions().stream()
                    .filter(c -> "ValidationError".equals(c.getType()))
                    .findFirst()
                    .orElseThrow();
            assertThat(validationCondition.getStatus()).isEqualTo(ConditionStatus.TRUE);
            assertThat(validationCondition.getMessage())
                    .contains("configmaps-ns")
                    .contains("test-ns");
        } finally {
            StatusManager.clean(registry);
        }
    }

    @SuppressWarnings("unchecked")
    private Context<ApicurioRegistry3> emptyContext() {
        return (Context<ApicurioRegistry3>) Proxy.newProxyInstance(
                Context.class.getClassLoader(),
                new Class<?>[]{Context.class},
                (proxy, method, args) -> "getSecondaryResources".equals(method.getName()) ? Set.of() : null);
    }

    private ApicurioRegistry3 deserialize(String path) {
        return ResourceFactory.deserialize(path, ApicurioRegistry3.class, CLASS_LOADER);
    }
}
