package io.apicurio.registry.operator.it;

import io.apicurio.registry.operator.api.v1.ApicurioRegistry3;
import io.apicurio.registry.operator.api.v1.spec.AutoscalingSpec;
import io.apicurio.registry.operator.api.v1.spec.ComponentSpec;
import io.apicurio.registry.operator.resource.ResourceFactory;
import io.fabric8.kubernetes.api.model.EnvVarBuilder;
import io.fabric8.kubernetes.api.model.autoscaling.v2.HorizontalPodAutoscaler;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static io.apicurio.registry.operator.Tags.FEATURE;
import static io.apicurio.registry.operator.Tags.FEATURE_B;
import static io.apicurio.registry.operator.api.v1.ContainerNames.REGISTRY_APP_CONTAINER_NAME;
import static io.apicurio.registry.operator.api.v1.ContainerNames.REGISTRY_UI_CONTAINER_NAME;
import static io.apicurio.registry.operator.api.v1.status.ConditionConstants.TYPE_VALIDATION_ERROR;
import static io.apicurio.registry.operator.api.v1.status.ConditionStatus.TRUE;
import static io.apicurio.registry.operator.resource.ResourceFactory.COMPONENT_APP;
import static io.apicurio.registry.operator.resource.ResourceFactory.COMPONENT_UI;
import static io.apicurio.registry.operator.resource.app.AppDeploymentResource.getContainerFromDeployment;
import static io.apicurio.registry.operator.utils.Mapper.YAML_MAPPER;
import static java.time.Duration.ofSeconds;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The /scale scenarios assume no live CPU metrics, so the HPA cannot race the simulated scale writes.
 */
@QuarkusTest
@Tag(FEATURE)
@Tag(FEATURE_B)
public class HorizontalPodAutoscalerITTest extends ITBase {

    private static final String FIELD_MANAGER = "apicurioregistry3reconciler";

    @Test
    void testHorizontalPodAutoscaler() {
        ApicurioRegistry3 registry = ResourceFactory.deserialize(
                "/k8s/examples/simple.apicurioregistry3.yaml", ApicurioRegistry3.class);

        var autoscaling = new AutoscalingSpec();
        autoscaling.setEnabled(true);
        autoscaling.setMinReplicas(1);
        autoscaling.setMaxReplicas(3);
        autoscaling.setTargetCPUUtilizationPercentage(70);
        registry.getSpec().getApp().setAutoscaling(autoscaling);

        client.resource(registry).create();

        checkDeploymentExists(registry, COMPONENT_APP, 1);

        String hpaName = registry.getMetadata().getName() + "-" + COMPONENT_APP
                + "-horizontalpodautoscaler";
        await().atMost(SHORT_DURATION).untilAsserted(() -> {
            HorizontalPodAutoscaler hpa = client.autoscaling().v2().horizontalPodAutoscalers()
                    .inNamespace(namespace).withName(hpaName).get();
            assertThat(hpa).isNotNull();
            assertThat(hpa.getSpec().getScaleTargetRef().getName())
                    .isEqualTo(registry.getMetadata().getName() + "-app-deployment");
            assertThat(hpa.getSpec().getMinReplicas()).isEqualTo(1);
            assertThat(hpa.getSpec().getMaxReplicas()).isEqualTo(3);
            assertThat(hpa.getSpec().getMetrics()).hasSize(1);
            assertThat(hpa.getSpec().getMetrics().get(0).getResource().getName()).isEqualTo("cpu");
            assertThat(hpa.getSpec().getMetrics().get(0).getResource().getTarget()
                    .getAverageUtilization()).isEqualTo(70);
        });

        var name = registry.getMetadata().getName();
        var cr = client.resources(ApicurioRegistry3.class).inNamespace(namespace).withName(name);
        client.apps().deployments().inNamespace(namespace).withName(name + "-app-deployment").scale(2);
        for (var marker : List.of("first", "second")) {
            var edited = cr.edit(r -> markDeployments(r, marker));
            awaitScaling(edited, 2, 1, marker);
        }
    }

    @ParameterizedTest(name = "remove {0} autoscaling, explicit replicas = {1}")
    @CsvSource({"app, true", "ui, true", "app, false", "ui, false"})
    void handsOffReplicasAndRestoresStaticScaling(String removeFrom, boolean explicitReplicas) {
        var registry = ResourceFactory.deserialize("/k8s/examples/simple.apicurioregistry3.yaml",
                ApicurioRegistry3.class);
        var name = "handoff-" + removeFrom + "-" + explicitReplicas;
        boolean removeAppBlock = COMPONENT_APP.equals(removeFrom);
        registry.getMetadata().setName(name);
        if (explicitReplicas) {
            registry.getSpec().getApp().setReplicas(2);
            registry.getSpec().getUi().setReplicas(3);
        }
        var cr = client.resources(ApicurioRegistry3.class).inNamespace(namespace).withName(name);
        var deployments = client.apps().deployments().inNamespace(namespace);
        var app = deployments.withName(name + "-app-deployment");
        var ui = deployments.withName(name + "-ui-deployment");
        var created = client.resource(registry).create();
        awaitScaling(created, explicitReplicas ? 2 : 1, explicitReplicas ? 3 : 1, null);

        var enabled = cr.edit(r -> {
            r.getSpec().getApp().setAutoscaling(autoscaling(4));
            r.getSpec().getUi().setAutoscaling(autoscaling(5));
            return r;
        });
        // The API server can default replicas to one during handoff. Check ownership before scaling.
        awaitScaling(enabled, null, null, null);

        // Simulate /scale writes. A new pod template proves that a later apply preserved each count.
        app.scale(3);
        ui.scale(4);
        var scaledUp = cr.edit(r -> markDeployments(r, "up"));
        awaitScaling(scaledUp, 3, 4, "up");

        app.scale(2);
        ui.scale(3);
        var scaledDown = cr.edit(r -> {
            if (explicitReplicas) {
                r.getSpec().getApp().setReplicas(3);
                r.getSpec().getUi().setReplicas(2);
            }
            return markDeployments(r, "down");
        });
        awaitScaling(scaledDown, 2, 3, "down");

        // Remove one block first. The other HPA must keep control until explicitly disabled.
        int appReplicas = explicitReplicas ? 3 : 1;
        int uiReplicas = explicitReplicas ? 2 : 1;
        var removed = cr.edit(r -> {
            var target = removeAppBlock ? r.getSpec().getApp() : r.getSpec().getUi();
            target.setAutoscaling(null);
            return r;
        });
        var removedSpec = removeAppBlock ? removed.getSpec().getApp() : removed.getSpec().getUi();
        assertThat(removedSpec.getAutoscaling()).isNull();
        awaitScaling(removed, removeAppBlock ? appReplicas : 2, removeAppBlock ? 3 : uiReplicas, "down");

        var disabled = cr.edit(r -> {
            var remaining = removeAppBlock ? r.getSpec().getUi() : r.getSpec().getApp();
            remaining.getAutoscaling().setEnabled(false);
            return r;
        });
        var disabledSpec = removeAppBlock ? disabled.getSpec().getUi() : disabled.getSpec().getApp();
        assertThat(disabledSpec.getAutoscaling().getEnabled()).isFalse();
        awaitScaling(disabled, appReplicas, uiReplicas, "down");

        // Once the operator owns replicas again it must repair drift on both Deployments.
        app.scale(2);
        ui.scale(3);
        var reconciled = cr.edit(r -> markDeployments(r, "static"));
        awaitScaling(reconciled, appReplicas, uiReplicas, "static");
    }

    private static AutoscalingSpec autoscaling(int maxReplicas) {
        return AutoscalingSpec.builder().enabled(true).minReplicas(1).maxReplicas(maxReplicas)
                .targetCPUUtilizationPercentage(80).build();
    }

    private static ApicurioRegistry3 markDeployments(ApicurioRegistry3 registry, String marker) {
        var env = List.of(new EnvVarBuilder().withName("RECONCILE_MARKER").withValue(marker).build());
        registry.getSpec().getApp().setEnv(env);
        registry.getSpec().getUi().setEnv(env);
        return registry;
    }

    private void awaitScaling(ApicurioRegistry3 expected, Integer appReplicas, Integer uiReplicas, String marker) {
        var name = expected.getMetadata().getName();
        await().pollInterval(ofSeconds(1)).atMost(MEDIUM_DURATION).untilAsserted(() -> {
            var current = client.resources(ApicurioRegistry3.class).inNamespace(namespace).withName(name).get();
            assertThat(current.getStatus()).isNotNull();
            assertThat(current.getStatus().getObservedGeneration())
                    .isEqualTo(expected.getMetadata().getGeneration());
            assertScaling(expected, COMPONENT_APP, appReplicas, marker);
            assertScaling(expected, COMPONENT_UI, uiReplicas, marker);

            var errors = assertThat(current.getStatus().getConditions())
                    .filteredOn(c -> TYPE_VALIDATION_ERROR.equals(c.getType()));
            boolean appConflict = hasConflict(expected.getSpec().getApp());
            boolean uiConflict = hasConflict(expected.getSpec().getUi());
            if (appConflict || uiConflict) {
                errors.singleElement().satisfies(error -> {
                    assertThat(error.getStatus()).isEqualTo(TRUE);
                    assertThat(error.getMessage().contains("spec.app.replicas")).isEqualTo(appConflict);
                    assertThat(error.getMessage().contains("spec.ui.replicas")).isEqualTo(uiConflict);
                });
            } else {
                errors.isEmpty();
            }
        });
    }

    private static boolean hasConflict(ComponentSpec spec) {
        return spec.getReplicas() != null && spec.getAutoscaling() != null
                && Boolean.TRUE.equals(spec.getAutoscaling().getEnabled());
    }

    private void assertScaling(ApicurioRegistry3 registry, String component, Integer replicas, String marker) {
        var app = COMPONENT_APP.equals(component);
        var spec = app ? registry.getSpec().getApp() : registry.getSpec().getUi();
        var autoscaling = spec.getAutoscaling();
        boolean enabled = autoscaling != null && Boolean.TRUE.equals(autoscaling.getEnabled());
        var prefix = registry.getMetadata().getName() + "-" + component;
        var deployment = client.apps().deployments().inNamespace(namespace).withName(prefix + "-deployment").get();
        assertThat(deployment).as(prefix).isNotNull();
        if (replicas != null) {
            assertThat(deployment.getSpec().getReplicas()).as(prefix).isEqualTo(replicas);
        }
        if (marker != null) {
            var container = getContainerFromDeployment(deployment,
                    app ? REGISTRY_APP_CONTAINER_NAME : REGISTRY_UI_CONTAINER_NAME);
            assertThat(container.getEnv()).anyMatch(e -> "RECONCILE_MARKER".equals(e.getName())
                    && marker.equals(e.getValue()));
        }
        assertThat(deployment.getMetadata().getManagedFields())
                .filteredOn(f -> FIELD_MANAGER.equals(f.getManager()) && "Apply".equals(f.getOperation()))
                .isNotEmpty().allSatisfy(f -> {
                    var fields = YAML_MAPPER.valueToTree(f.getFieldsV1()).path("f:spec");
                    assertThat(fields.has("f:template")).as("%s operator template ownership", prefix).isTrue();
                    assertThat(fields.has("f:replicas")).as("%s operator replica ownership", prefix)
                            .isEqualTo(!enabled);
                });

        var hpa = client.autoscaling().v2().horizontalPodAutoscalers().inNamespace(namespace)
                .withName(prefix + "-horizontalpodautoscaler").get();
        if (enabled) {
            assertThat(hpa).isNotNull();
            assertThat(hpa.getSpec().getScaleTargetRef().getName()).isEqualTo(prefix + "-deployment");
            assertThat(hpa.getSpec().getMaxReplicas()).isEqualTo(autoscaling.getMaxReplicas());
        } else {
            assertThat(hpa).isNull();
        }
    }

    @Test
    void testHorizontalPodAutoscalerWithMemory() {
        ApicurioRegistry3 registry = ResourceFactory.deserialize(
                "/k8s/examples/simple.apicurioregistry3.yaml", ApicurioRegistry3.class);

        var autoscaling = new AutoscalingSpec();
        autoscaling.setEnabled(true);
        autoscaling.setMinReplicas(2);
        autoscaling.setMaxReplicas(5);
        autoscaling.setTargetCPUUtilizationPercentage(60);
        autoscaling.setTargetMemoryUtilizationPercentage(75);
        registry.getSpec().getApp().setAutoscaling(autoscaling);

        client.resource(registry).create();

        checkDeploymentExists(registry, COMPONENT_APP, 2);

        String hpaName = registry.getMetadata().getName() + "-" + COMPONENT_APP
                + "-horizontalpodautoscaler";
        await().atMost(SHORT_DURATION).untilAsserted(() -> {
            HorizontalPodAutoscaler hpa = client.autoscaling().v2().horizontalPodAutoscalers()
                    .inNamespace(namespace).withName(hpaName).get();
            assertThat(hpa).isNotNull();
            assertThat(hpa.getSpec().getMinReplicas()).isEqualTo(2);
            assertThat(hpa.getSpec().getMaxReplicas()).isEqualTo(5);
            assertThat(hpa.getSpec().getMetrics()).hasSize(2);
        });
    }

    @Test
    void testHorizontalPodAutoscalerNotCreatedWhenDisabled() {
        ApicurioRegistry3 registry = ResourceFactory.deserialize(
                "/k8s/examples/simple.apicurioregistry3.yaml", ApicurioRegistry3.class);
        client.resource(registry).create();

        checkDeploymentExists(registry, COMPONENT_APP, 1);

        String hpaName = registry.getMetadata().getName() + "-" + COMPONENT_APP
                + "-horizontalpodautoscaler";
        await().during(SHORT_DURATION).atMost(MEDIUM_DURATION).untilAsserted(() -> {
            HorizontalPodAutoscaler hpa = client.autoscaling().v2().horizontalPodAutoscalers()
                    .inNamespace(namespace).withName(hpaName).get();
            assertThat(hpa).isNull();
        });
    }
}
