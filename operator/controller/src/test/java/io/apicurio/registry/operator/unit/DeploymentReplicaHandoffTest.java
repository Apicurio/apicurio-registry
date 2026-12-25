package io.apicurio.registry.operator.unit;

import io.apicurio.registry.operator.api.v1.ApicurioRegistry3;
import io.apicurio.registry.operator.api.v1.spec.AutoscalingSpec;
import io.apicurio.registry.operator.resource.ResourceFactory;
import io.apicurio.registry.operator.resource.app.AppDeploymentResource;
import io.apicurio.registry.operator.resource.ui.UIDeploymentResource;
import io.fabric8.kubernetes.api.model.apps.Deployment;
import io.fabric8.kubernetes.api.model.apps.DeploymentBuilder;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.dsl.NamespaceableResource;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import io.javaoperatorsdk.operator.api.reconciler.ResourceOperations;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;

import java.util.Map;

import static io.apicurio.registry.operator.resource.ResourceFactory.COMPONENT_APP;
import static io.apicurio.registry.operator.resource.ResourceKey.APP_DEPLOYMENT_KEY;
import static io.apicurio.registry.operator.resource.ResourceKey.UI_DEPLOYMENT_KEY;
import static io.apicurio.registry.operator.utils.Mapper.YAML_MAPPER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.calls;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class DeploymentReplicaHandoffTest {

    private final ApicurioRegistry3 registry = ResourceFactory.deserialize(
            "k8s/examples/simple.apicurioregistry3.yaml", ApicurioRegistry3.class,
            DeploymentReplicaHandoffTest.class.getClassLoader());

    @SuppressWarnings("unchecked")
    private final Context<ApicurioRegistry3> context = mock(Context.class, RETURNS_DEEP_STUBS);

    @SuppressWarnings("unchecked")
    private final NamespaceableResource<Deployment> patch = mock(NamespaceableResource.class, RETURNS_SELF);

    @SuppressWarnings("unchecked")
    private final ResourceOperations<ApicurioRegistry3> operations = mock(ResourceOperations.class);

    @BeforeEach
    void setup() {
        registry.getMetadata().setNamespace("test");
        registry.getMetadata().setUid("registry-uid");
        registry.getSpec().getApp().setAutoscaling(AutoscalingSpec.builder().enabled(true).minReplicas(2).build());
        registry.getSpec().getUi().setAutoscaling(AutoscalingSpec.builder().enabled(true).minReplicas(3).build());
        when(context.resourceOperations()).thenReturn(operations);
        var controller = context.getControllerConfiguration();
        when(controller.fieldManager()).thenReturn("operator");
        when(controller.getConfigurationService().shouldUseSSA(any(), eq(Deployment.class), any())).thenReturn(true);
        when(context.getClient().resource(any(Deployment.class))).thenReturn(patch);
    }

    @ParameterizedTest
    @CsvSource({"app, true, 2", "ui, true, 3", "app, false, 5", "ui, false, 4"})
    void sharesOnlyReplicasBeforeOmittingThem(String component, boolean create, int replicas) {
        var app = COMPONENT_APP.equals(component);
        var resource = app ? new AppDeploymentResource() : new UIDeploymentResource();
        var desired = (app ? APP_DEPLOYMENT_KEY : UI_DEPLOYMENT_KEY).getFactory().apply(registry);
        var actual = liveDeployment(desired, "operator", replicas);
        when(operations.serverSideApply(any(Deployment.class), isNull())).thenReturn(actual);
        var order = inOrder(operations, context.getClient(), patch);

        if (create) {
            resource.create(desired, registry, context);
            var initial = ArgumentCaptor.forClass(Deployment.class);
            order.verify(operations, calls(1)).serverSideApply(initial.capture(), isNull());
            assertThat(initial.getValue().getSpec().getReplicas()).isEqualTo(replicas);
            assertThat(initial.getValue().getSpec().getTemplate()).isEqualTo(desired.getSpec().getTemplate());
        } else {
            resource.update(actual, desired, registry, context);
        }

        var handoff = ArgumentCaptor.forClass(Deployment.class);
        order.verify(context.getClient()).resource(handoff.capture());
        order.verify(patch).fieldManager("apicurio-handover-to-hpa");
        order.verify(patch).serverSideApply();
        verify(patch, never()).forceConflicts();
        assertThat(handoff.getValue().getMetadata().getName()).isEqualTo(actual.getMetadata().getName());
        assertThat(handoff.getValue().getMetadata().getNamespace()).isEqualTo("test");
        var spec = YAML_MAPPER.valueToTree(handoff.getValue().getSpec());
        assertThat(spec).isEqualTo(YAML_MAPPER.valueToTree(Map.of("replicas", replicas)));
        order.verify(operations).serverSideApply(desired, null);
        verifyNoMoreInteractions(operations);
        assertThat(desired.getSpec().getReplicas()).isNull();
    }

    @Test
    void createsStaticDeploymentWithoutHandoff() {
        registry.getSpec().getApp().setAutoscaling(null);
        registry.getSpec().getApp().setReplicas(3);
        var desired = APP_DEPLOYMENT_KEY.getFactory().apply(registry);
        when(operations.serverSideApply(desired, null)).thenReturn(desired);
        var created = new AppDeploymentResource().create(desired, registry, context);
        assertThat(created.getSpec().getReplicas()).isEqualTo(3);
        verify(operations).serverSideApply(desired, null);
        verifyNoInteractions(patch);
    }

    @Test
    void doesNotReapplyReplicasAfterHandoff() {
        var desired = APP_DEPLOYMENT_KEY.getFactory().apply(registry);
        var actual = new DeploymentBuilder(liveDeployment(desired, "apicurio-handover-to-hpa", 4))
                .editMetadata().addNewManagedField().withManager("operator").withOperation("Apply")
                .withNewFieldsV1().addToAdditionalProperties("f:spec", Map.of("f:template", Map.of()))
                .endFieldsV1().endManagedField().endMetadata().build();
        when(operations.serverSideApply(desired, null)).thenReturn(actual);
        new AppDeploymentResource().update(actual, desired, registry, context);
        verifyNoInteractions(patch);
        verify(operations).serverSideApply(desired, null);
        assertThat(desired.getSpec().getReplicas()).isNull();
    }

    @Test
    void doesNotDropOwnershipWhenHandoffFails() {
        var desired = UI_DEPLOYMENT_KEY.getFactory().apply(registry);
        var actual = liveDeployment(desired, "operator", 4);
        var conflict = new KubernetesClientException("concurrent scale", 409, null);
        when(patch.serverSideApply()).thenThrow(conflict);
        var resource = new UIDeploymentResource();
        assertThatThrownBy(() -> resource.update(actual, desired, registry, context)).isSameAs(conflict);
        verifyNoInteractions(operations);
    }

    private static Deployment liveDeployment(Deployment desired, String manager, int replicas) {
        return new DeploymentBuilder(desired)
                .editMetadata().addNewManagedField().withManager(manager).withOperation("Apply")
                .withNewFieldsV1().addToAdditionalProperties("f:spec", Map.of("f:replicas", Map.of()))
                .endFieldsV1().endManagedField().endMetadata()
                .editSpec().withReplicas(replicas).endSpec().build();
    }
}
