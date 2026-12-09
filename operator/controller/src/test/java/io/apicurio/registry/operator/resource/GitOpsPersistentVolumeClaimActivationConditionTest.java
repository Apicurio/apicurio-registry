package io.apicurio.registry.operator.resource;

import io.apicurio.registry.operator.api.v1.ApicurioRegistry3;
import io.apicurio.registry.operator.feat.GitOps;
import io.apicurio.registry.operator.resource.app.GitOpsPersistentVolumeClaimResource;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import org.junit.jupiter.api.Test;

import static io.apicurio.registry.operator.resource.ActivationConditions.GitOpsPersistentVolumeClaimActivationCondition;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * The GitOps PVC's activation condition is deliberately the one exception to the "not managed -> call
 * delete()" convention every other dependent resource in this codebase follows: see the design note in
 * {@link GitOpsPersistentVolumeClaimActivationCondition}.
 */
@SuppressWarnings("unchecked")
class GitOpsPersistentVolumeClaimActivationConditionTest {

    @Test
    void testNeverDeletesTheClaimWhenNotManaged() {
        var primary = mock(ApicurioRegistry3.class);
        var context = mock(Context.class);
        var resource = mock(GitOpsPersistentVolumeClaimResource.class);
        var condition = new GitOpsPersistentVolumeClaimActivationCondition();

        try (var gitOps = mockStatic(GitOps.class)) {
            gitOps.when(() -> GitOps.isOperatorManagedPersistentVolumeClaim(primary)).thenReturn(false);

            boolean isMet = condition.isMet(resource, primary, context);

            assertThat(isMet).isFalse();
            verify(resource, never()).delete(primary, context);
        }
    }
}
