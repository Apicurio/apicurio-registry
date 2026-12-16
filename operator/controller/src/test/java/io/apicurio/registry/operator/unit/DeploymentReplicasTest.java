package io.apicurio.registry.operator.unit;

import io.apicurio.registry.operator.api.v1.ApicurioRegistry3;
import io.apicurio.registry.operator.api.v1.spec.AutoscalingSpec;
import io.apicurio.registry.operator.resource.ResourceFactory;
import io.apicurio.registry.operator.status.StatusManager;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static io.apicurio.registry.operator.api.v1.status.ConditionConstants.TYPE_VALIDATION_ERROR;
import static io.apicurio.registry.operator.api.v1.status.ConditionStatus.TRUE;
import static io.apicurio.registry.operator.resource.ResourceFactory.COMPONENT_APP;
import static io.apicurio.registry.operator.resource.ResourceKey.APP_DEPLOYMENT_KEY;
import static io.apicurio.registry.operator.resource.ResourceKey.UI_DEPLOYMENT_KEY;
import static io.apicurio.registry.operator.utils.Mapper.YAML_MAPPER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class DeploymentReplicasTest {

    private final ApicurioRegistry3 registry = ResourceFactory.deserialize(
            "k8s/examples/simple.apicurioregistry3.yaml", ApicurioRegistry3.class,
            DeploymentReplicasTest.class.getClassLoader());

    @AfterEach
    void cleanStatus() {
        StatusManager.clean(registry);
    }

    @ParameterizedTest(name = "{0}, remove block = {1}, static replicas = {2}, updated replicas = {3}")
    @CsvSource(nullValues = "-", value = {
            "app, false, 2, -", "app, true, 2, -", "app, false, 2, 4", "app, true, 2, 4",
            "ui,  false, 2, -", "ui,  true, 2, -", "ui,  false, 2, 4", "ui,  true, 2, 4",
            "app, false, -, -", "app, true, -, -", "ui, false, -, -", "ui, true, -, -"
    })
    void restoresReplicasAfterAutoscaling(String component, boolean removeBlock, Integer replicas,
            Integer updatedReplicas) {
        registry.getMetadata().setName("replicas-%s-%s-%s-%s"
                .formatted(component, removeBlock, replicas, updatedReplicas));
        var app = COMPONENT_APP.equals(component);
        var target = app ? registry.getSpec().getApp() : registry.getSpec().getUi();
        var other = app ? registry.getSpec().getUi() : registry.getSpec().getApp();
        var deployment = (app ? APP_DEPLOYMENT_KEY : UI_DEPLOYMENT_KEY).getFactory();
        var otherDeployment = (app ? UI_DEPLOYMENT_KEY : APP_DEPLOYMENT_KEY).getFactory();

        target.setReplicas(replicas);
        other.setReplicas(3);
        int expected = replicas == null ? 1 : replicas;
        assertThat(deployment.apply(registry).getSpec().getReplicas()).isEqualTo(expected);

        target.setAutoscaling(AutoscalingSpec.builder().enabled(true).minReplicas(2).maxReplicas(5).build());
        var desired = deployment.apply(registry).getSpec();
        assertThat(desired.getReplicas()).isNull();
        assertThat(YAML_MAPPER.valueToTree(desired).has("replicas")).isFalse();
        assertThat(otherDeployment.apply(registry).getSpec().getReplicas()).isEqualTo(3);
        assertValidation(component, replicas != null);

        if (updatedReplicas != null) {
            target.setReplicas(updatedReplicas);
            expected = updatedReplicas;
            assertThat(deployment.apply(registry).getSpec().getReplicas()).isNull();
            assertValidation(component, true);
        }

        if (removeBlock) {
            target.setAutoscaling(null);
        } else {
            target.getAutoscaling().setEnabled(false);
        }
        assertThat(deployment.apply(registry).getSpec().getReplicas()).isEqualTo(expected);
        assertThat(otherDeployment.apply(registry).getSpec().getReplicas()).isEqualTo(3);
        assertValidation(component, false);
    }

    @SuppressWarnings("unchecked")
    private void assertValidation(String component, boolean expected) {
        Context<ApicurioRegistry3> context = mock(Context.class);
        var conditions = StatusManager.get(registry).applyStatus(registry, context).getStatus().getConditions();
        var errors = assertThat(conditions).filteredOn(c -> TYPE_VALIDATION_ERROR.equals(c.getType()));
        if (expected) {
            errors.singleElement().satisfies(c -> {
                assertThat(c.getStatus()).isEqualTo(TRUE);
                assertThat(c.getMessage()).contains(("Both spec.%s.replicas and spec.%s.autoscaling are configured. "
                        + "The replicas field will be ignored when autoscaling is enabled.")
                        .formatted(component, component));
            });
        } else {
            errors.isEmpty();
        }
    }
}
