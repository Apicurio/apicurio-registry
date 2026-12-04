package io.apicurio.registry.operator.resource.app;

import io.apicurio.registry.operator.api.v1.ApicurioRegistry3;
import io.apicurio.registry.operator.feat.GitOps;
import io.apicurio.registry.operator.resource.Labels;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.PersistentVolumeClaim;
import io.fabric8.kubernetes.api.model.PersistentVolumeClaimBuilder;
import io.fabric8.kubernetes.api.model.Quantity;
import io.fabric8.kubernetes.api.model.VolumeResourceRequirementsBuilder;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import io.javaoperatorsdk.operator.processing.dependent.kubernetes.CRUDKubernetesDependentResource;
import io.javaoperatorsdk.operator.processing.dependent.kubernetes.KubernetesDependent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;

import static io.apicurio.registry.operator.resource.ResourceFactory.COMPONENT_APP;
import static io.apicurio.registry.operator.utils.Mapper.toYAML;
import static io.apicurio.registry.operator.utils.Utils.isBlank;

/**
 * A PersistentVolumeClaim for the GitOps repository volume, in place of the default emptyDir, so a
 * single-replica deployment (push mode, or any GitOps deployment with {@code spec.app.storage.gitops
 * .persistence} set) keeps its data when the pod is replaced -- an emptyDir is deleted by a rollout, a
 * node drain, or an eviction. See #11132.
 * <p>
 * Only created when the user asks the operator to manage the claim (no {@code existingClaim} given);
 * see {@link GitOps#isOperatorManagedPersistentVolumeClaim(ApicurioRegistry3)}. Several of a PVC's
 * fields are immutable once created (access modes, storage class, and a storage size decrease), so
 * changing {@code size} or {@code storageClassName} after the claim exists may fail to apply; that
 * mirrors Kubernetes' own behavior for the claim type and isn't specific to this operator.
 */
@KubernetesDependent
public class GitOpsPersistentVolumeClaimResource
        extends CRUDKubernetesDependentResource<PersistentVolumeClaim, ApicurioRegistry3> {

    private static final Logger log = LoggerFactory.getLogger(GitOpsPersistentVolumeClaimResource.class);

    private static final String DEFAULT_SIZE = "1Gi";

    public GitOpsPersistentVolumeClaimResource() {
        super(PersistentVolumeClaim.class);
    }

    @Override
    protected PersistentVolumeClaim desired(ApicurioRegistry3 primary, Context<ApicurioRegistry3> context) {
        var persistence = primary.getSpec().getApp().getStorage().getGitops().getPersistence();
        var size = !isBlank(persistence.getSize()) ? persistence.getSize() : DEFAULT_SIZE;

        var pvc = new PersistentVolumeClaimBuilder()
                .withMetadata(new ObjectMetaBuilder()
                        .withName(GitOps.getPersistentVolumeClaimName(primary))
                        .withNamespace(primary.getMetadata().getNamespace())
                        .withLabels(Labels.getSelectorLabels(primary, COMPONENT_APP))
                        .build())
                .withNewSpec()
                .withAccessModes("ReadWriteOnce")
                .withResources(new VolumeResourceRequirementsBuilder()
                        .withRequests(Map.of("storage", new Quantity(size)))
                        .build())
                .withStorageClassName(persistence.getStorageClassName())
                .endSpec()
                .build();

        log.trace("Desired GitOpsPersistentVolumeClaimResource is {}", toYAML(pvc));
        return pvc;
    }
}
