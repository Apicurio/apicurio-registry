package io.apicurio.registry.operator.resource.app;

import io.apicurio.registry.operator.api.v1.ApicurioRegistry3;
import io.apicurio.registry.operator.feat.GitOps;
import io.apicurio.registry.operator.resource.ResourceFactory;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GitOpsPersistentVolumeClaimResourceTest {

    private static final ClassLoader CLASS_LOADER = GitOpsPersistentVolumeClaimResourceTest.class
            .getClassLoader();

    @Test
    void testDesiredUsesConfiguredSizeAndStorageClass() {
        var registry = deserialize("k8s/examples/gitops/example-push-persistent.yaml");
        var resource = new GitOpsPersistentVolumeClaimResource();

        var pvc = resource.desired(registry, null);

        assertThat(pvc.getMetadata().getName()).isEqualTo(GitOps.getPersistentVolumeClaimName(registry));
        assertThat(pvc.getSpec().getAccessModes()).containsExactly("ReadWriteOnce");
        assertThat(pvc.getSpec().getStorageClassName()).isEqualTo("standard");
        assertThat(pvc.getSpec().getResources().getRequests().get("storage").getAmount())
                .isEqualTo("2");
        assertThat(pvc.getSpec().getResources().getRequests().get("storage").getFormat())
                .isEqualTo("Gi");
    }

    @Test
    void testDesiredFallsBackToDefaultSizeWhenUnset() {
        var registry = deserialize("k8s/examples/gitops/example-push-persistent.yaml");
        registry.getSpec().getApp().getStorage().getGitops().getPersistence().setSize(null);
        var resource = new GitOpsPersistentVolumeClaimResource();

        var pvc = resource.desired(registry, null);

        assertThat(pvc.getSpec().getResources().getRequests().get("storage").getAmount())
                .isEqualTo("1");
        assertThat(pvc.getSpec().getResources().getRequests().get("storage").getFormat())
                .isEqualTo("Gi");
    }

    private ApicurioRegistry3 deserialize(String path) {
        return ResourceFactory.deserialize(path, ApicurioRegistry3.class, CLASS_LOADER);
    }
}
