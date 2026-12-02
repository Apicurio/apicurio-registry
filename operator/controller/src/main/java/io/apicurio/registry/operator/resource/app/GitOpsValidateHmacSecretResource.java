package io.apicurio.registry.operator.resource.app;

import io.apicurio.registry.operator.api.v1.ApicurioRegistry3;
import io.apicurio.registry.operator.feat.GitOps;
import io.apicurio.registry.operator.resource.Labels;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import io.javaoperatorsdk.operator.processing.dependent.kubernetes.CRUDKubernetesDependentResource;
import io.javaoperatorsdk.operator.processing.dependent.kubernetes.KubernetesDependent;
import io.apicurio.registry.operator.utils.Utils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

import static io.apicurio.registry.operator.resource.ResourceFactory.COMPONENT_APP;
import static io.apicurio.registry.operator.resource.ResourceKey.GITOPS_VALIDATE_HMAC_SECRET_KEY;

/**
 * A Secret holding the shared HMAC key GitOps uses to sign and verify self-describing validation task
 * IDs ({@code apicurio.gitops.validate.hmac-key}, see #10836 and #9600). Without a shared key, each
 * replica generates its own random one at startup, and a task created on one replica can't be verified
 * by another -- the exact problem the HMAC-signed task ID exists to solve.
 * <p>
 * The key is generated once and reused on every later reconcile: regenerating it would invalidate every
 * in-flight validation task ID, and every other replica's copy, each time any single replica's pod
 * triggers a reconcile.
 */
@KubernetesDependent
public class GitOpsValidateHmacSecretResource
        extends CRUDKubernetesDependentResource<Secret, ApicurioRegistry3> {

    private static final Logger log = LoggerFactory.getLogger(GitOpsValidateHmacSecretResource.class);

    // 32 bytes is the minimum GitOpsConfig enforces for apicurio.gitops.validate.hmac-key.
    private static final int KEY_LENGTH_BYTES = 32;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    public GitOpsValidateHmacSecretResource() {
        super(Secret.class);
    }

    @Override
    protected Secret desired(ApicurioRegistry3 primary, Context<ApicurioRegistry3> context) {
        var existingValue = context == null ? null
                : Utils.getSecondaryResource(context, primary, GITOPS_VALIDATE_HMAC_SECRET_KEY)
                        .map(Secret::getData)
                        .map(data -> data.get(GitOps.HMAC_SECRET_DATA_KEY))
                        .orElse(null);
        var value = existingValue != null ? existingValue : generateKey();

        var secret = new SecretBuilder()
                .withMetadata(new ObjectMetaBuilder()
                        .withName(GitOps.getHmacSecretName(primary))
                        .withNamespace(primary.getMetadata().getNamespace())
                        .withLabels(Labels.getSelectorLabels(primary, COMPONENT_APP))
                        .build())
                .addToData(GitOps.HMAC_SECRET_DATA_KEY, value)
                .build();

        log.trace("Desired GitOpsValidateHmacSecretResource for {} (value omitted)",
                primary.getMetadata().getName());
        return secret;
    }

    private static String generateKey() {
        var bytes = new byte[KEY_LENGTH_BYTES];
        SECURE_RANDOM.nextBytes(bytes);
        // Base64-encode twice: a Kubernetes Secret's `data` map already holds base64, decoded once by
        // the kubelet when injecting it as the env var's value; the 32 raw random bytes it would
        // otherwise inject can contain a NUL byte, which truncates an env var (env vars are
        // NUL-terminated C strings), silently handing GitOpsConfig fewer than the 32 bytes it requires
        // and crashing the pod. One extra encoding first makes the value the kubelet decodes to a
        // printable, NUL-free base64 string -- which is what GitOpsConfig then uses directly as the
        // key's bytes, not decoded further.
        var printableKey = Base64.getEncoder().encodeToString(bytes);
        return Base64.getEncoder().encodeToString(printableKey.getBytes(StandardCharsets.UTF_8));
    }
}
