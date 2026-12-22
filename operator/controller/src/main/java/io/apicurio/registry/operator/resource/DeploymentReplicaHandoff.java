package io.apicurio.registry.operator.resource;

import io.apicurio.registry.operator.api.v1.ApicurioRegistry3;
import io.apicurio.registry.operator.api.v1.spec.ComponentSpec;
import io.fabric8.kubernetes.api.model.apps.Deployment;
import io.fabric8.kubernetes.api.model.apps.DeploymentBuilder;
import io.javaoperatorsdk.operator.api.reconciler.Context;

import java.util.Map;

import static io.apicurio.registry.operator.Constants.DEFAULT_REPLICAS;
import static java.util.Optional.ofNullable;

public final class DeploymentReplicaHandoff {

    private static final String HANDOFF_MANAGER = "apicurio-handover-to-hpa";

    private DeploymentReplicaHandoff() {
    }

    // A replicas-only apply cannot create a valid Deployment. Start at the HPA minimum
    // and keep the original desired object free of replicas for the subsequent update.
    public static Deployment initialDeployment(Deployment desired, ComponentSpec component) {
        var minimum = ofNullable(component.getAutoscaling().getMinReplicas()).orElse(DEFAULT_REPLICAS);
        return new DeploymentBuilder(desired).editSpec().withReplicas(minimum).endSpec().build();
    }

    public static void beforeUpdate(Deployment actual, Deployment desired, Context<ApicurioRegistry3> context) {
        if (desired.getSpec().getReplicas() == null
                && ownsReplicas(actual, context.getControllerConfiguration().fieldManager())) {
            // Share the live value before omitting it, otherwise Kubernetes defaults replicas to one.
            // Never force this apply. If the HPA scales concurrently, let the SDK retry with fresh state.
            var handoff = new DeploymentBuilder()
                    .withNewMetadata().withName(actual.getMetadata().getName())
                    .withNamespace(actual.getMetadata().getNamespace()).endMetadata()
                    .withNewSpec().withReplicas(actual.getSpec().getReplicas()).endSpec()
                    .build();
            context.getClient().resource(handoff).fieldManager(HANDOFF_MANAGER).serverSideApply();
        }
    }

    private static boolean ownsReplicas(Deployment deployment, String manager) {
        return deployment.getMetadata().getManagedFields().stream()
                .anyMatch(field -> manager.equals(field.getManager()) && "Apply".equals(field.getOperation())
                        && field.getFieldsV1().getAdditionalProperties().get("f:spec") instanceof Map<?, ?> spec
                        && spec.containsKey("f:replicas"));
    }
}
