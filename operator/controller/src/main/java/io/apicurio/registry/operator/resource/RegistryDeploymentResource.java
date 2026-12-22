package io.apicurio.registry.operator.resource;

import io.apicurio.registry.operator.api.v1.ApicurioRegistry3;
import io.apicurio.registry.operator.api.v1.ApicurioRegistry3Spec;
import io.apicurio.registry.operator.api.v1.spec.ComponentSpec;
import io.fabric8.kubernetes.api.model.apps.Deployment;
import io.fabric8.kubernetes.api.model.apps.DeploymentBuilder;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import io.javaoperatorsdk.operator.processing.dependent.kubernetes.CRUDKubernetesDependentResource;

import java.util.Map;
import java.util.function.Function;

import static io.apicurio.registry.operator.Constants.DEFAULT_REPLICAS;
import static java.util.Optional.ofNullable;

public abstract class RegistryDeploymentResource extends CRUDKubernetesDependentResource<Deployment, ApicurioRegistry3> {

    private static final String HANDOFF_MANAGER = "apicurio-handover-to-hpa";

    private final Function<ApicurioRegistry3Spec, ComponentSpec> component;

    protected RegistryDeploymentResource(Function<ApicurioRegistry3Spec, ComponentSpec> component) {
        super(Deployment.class);
        this.component = component;
    }

    @Override
    public Deployment create(Deployment desired, ApicurioRegistry3 primary, Context<ApicurioRegistry3> context) {
        if (desired.getSpec().getReplicas() != null) {
            return super.create(desired, primary, context);
        }

        // A replicas-only apply cannot create a valid Deployment. Seed the full Deployment at
        // the HPA minimum, then use the same handoff as an upgrade before the first reconcile ends.
        var autoscaling = component.apply(primary.getSpec()).getAutoscaling();
        var initial = new DeploymentBuilder(desired).editSpec()
                .withReplicas(ofNullable(autoscaling.getMinReplicas()).orElse(DEFAULT_REPLICAS))
                .endSpec().build();
        var created = super.create(initial, primary, context);
        return update(created, desired, primary, context);
    }

    @Override
    public Deployment update(Deployment actual, Deployment desired, ApicurioRegistry3 primary,
            Context<ApicurioRegistry3> context) {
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
        return super.update(actual, desired, primary, context);
    }

    private static boolean ownsReplicas(Deployment deployment, String manager) {
        return deployment.getMetadata().getManagedFields().stream()
                .anyMatch(field -> manager.equals(field.getManager()) && "Apply".equals(field.getOperation())
                        && field.getFieldsV1().getAdditionalProperties().get("f:spec") instanceof Map<?, ?> spec
                        && spec.containsKey("f:replicas"));
    }
}
