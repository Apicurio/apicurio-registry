package io.apicurio.registry.operator.unit;

import io.apicurio.registry.operator.api.v1.ApicurioRegistry3;
import io.apicurio.registry.operator.api.v1.spec.AutoscalingSpec;
import io.apicurio.registry.operator.resource.ResourceFactory;
import io.apicurio.registry.operator.status.StatusManager;
import io.apicurio.registry.operator.status.ValidationErrorConditionManager;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DeploymentReplicasTest {

    private final ApicurioRegistry3 registry = ResourceFactory.deserialize(
            "k8s/examples/simple.apicurioregistry3.yaml", ApicurioRegistry3.class,
            DeploymentReplicasTest.class.getClassLoader());

    @Test
    void appAutoscalingLeavesUiReplicasAlone() {
        var app = registry.getSpec().getApp();
        app.setAutoscaling(AutoscalingSpec.builder().enabled(true).minReplicas(2).maxReplicas(5).build());
        registry.getSpec().getUi().setReplicas(3);

        assertThat(ResourceFactory.INSTANCE.getDefaultAppDeployment(registry).getSpec().getReplicas()).isNull();
        assertThat(ResourceFactory.INSTANCE.getDefaultUIDeployment(registry).getSpec().getReplicas()).isEqualTo(3);

        app.getAutoscaling().setEnabled(false);
        assertThat(ResourceFactory.INSTANCE.getDefaultAppDeployment(registry).getSpec().getReplicas()).isEqualTo(1);
    }

    @Test
    void uiAutoscalingIgnoresStaticReplicasUntilDisabled() {
        registry.getMetadata().setName("ui-replicas-conflict");
        var ui = registry.getSpec().getUi();
        ui.setReplicas(4);
        ui.setAutoscaling(AutoscalingSpec.builder().enabled(true).minReplicas(2).maxReplicas(5).build());

        try {
            assertThat(ResourceFactory.INSTANCE.getDefaultUIDeployment(registry).getSpec().getReplicas()).isNull();
            assertThat(StatusManager.get(registry).getConditionManager(ValidationErrorConditionManager.class)
                    .getErrors()).containsExactly("Both spec.ui.replicas and spec.ui.autoscaling are configured. "
                            + "The replicas field will be ignored when autoscaling is enabled.");
        } finally {
            StatusManager.clean(registry);
        }

        ui.getAutoscaling().setEnabled(false);
        assertThat(ResourceFactory.INSTANCE.getDefaultUIDeployment(registry).getSpec().getReplicas()).isEqualTo(4);
    }
}
