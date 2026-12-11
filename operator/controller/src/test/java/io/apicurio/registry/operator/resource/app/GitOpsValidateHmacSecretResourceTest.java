package io.apicurio.registry.operator.resource.app;

import io.apicurio.registry.operator.api.v1.ApicurioRegistry3;
import io.apicurio.registry.operator.feat.GitOps;
import io.apicurio.registry.operator.resource.Labels;
import io.apicurio.registry.operator.resource.ResourceFactory;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Set;

import static io.apicurio.registry.operator.resource.ResourceFactory.COMPONENT_APP;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GitOpsValidateHmacSecretResourceTest {

    private static final ClassLoader CLASS_LOADER = GitOpsValidateHmacSecretResourceTest.class.getClassLoader();

    @Test
    void testGeneratesA32ByteKeyWhenNoneExists() {
        var registry = deserialize("k8s/examples/gitops/example-pull-https.yaml");
        var resource = new GitOpsValidateHmacSecretResource();
        var context = mockContext(Set.of());

        var secret = resource.desired(registry, context);

        assertThat(secret.getMetadata().getName()).isEqualTo(GitOps.getHmacSecretName(registry));
        var value = secret.getData().get(GitOps.HMAC_SECRET_DATA_KEY);
        assertThat(value).isNotNull();
        // One decode (what Kubernetes does when injecting the env var) must land on printable,
        // NUL-free text -- not 32 arbitrary bytes that could contain one and get truncated.
        var afterOneDecode = Base64.getDecoder().decode(value);
        assertThat(new String(afterOneDecode, StandardCharsets.UTF_8))
                .doesNotContain("\0")
                .matches("[A-Za-z0-9+/=]+");
        // A second decode recovers the original 32 random bytes.
        assertThat(Base64.getDecoder().decode(afterOneDecode)).hasSize(32);
    }

    @Test
    void testReusesTheExistingKeyAcrossReconciles() {
        var registry = deserialize("k8s/examples/gitops/example-pull-https.yaml");
        var resource = new GitOpsValidateHmacSecretResource();
        var printableKey = Base64.getEncoder().encodeToString(new byte[32]);
        var existingValue = Base64.getEncoder().encodeToString(printableKey.getBytes(StandardCharsets.UTF_8));
        var existingSecret = new SecretBuilder()
                .withMetadata(new ObjectMetaBuilder()
                        .withName(GitOps.getHmacSecretName(registry))
                        .withLabels(Labels.getSelectorLabels(registry, COMPONENT_APP))
                        .build())
                .addToData(GitOps.HMAC_SECRET_DATA_KEY, existingValue)
                .build();
        var context = mockContext(Set.of(existingSecret));

        var secret = resource.desired(registry, context);

        assertThat(secret.getData().get(GitOps.HMAC_SECRET_DATA_KEY)).isEqualTo(existingValue);
    }

    @Test
    void testGeneratesANewKeyWhenContextIsNull() {
        var registry = deserialize("k8s/examples/gitops/example-pull-https.yaml");
        var resource = new GitOpsValidateHmacSecretResource();

        var secret = resource.desired(registry, null);

        var value = secret.getData().get(GitOps.HMAC_SECRET_DATA_KEY);
        assertThat(value).isNotNull();
        var afterOneDecode = Base64.getDecoder().decode(value);
        assertThat(Base64.getDecoder().decode(afterOneDecode)).hasSize(32);
    }

    @Test
    void testGeneratedKeyNeverContainsANulByteAfterOneDecodeAcrossManyTrials() {
        // Regression test for a bug found in review: a single-encoded key's raw bytes could contain a
        // NUL byte about 11.8% of the time, truncating the env var Kubernetes injects from it and
        // crashing the pod on startup. Run enough trials that, if the fix regressed back to a single
        // encoding, this would almost certainly catch it.
        var registry = deserialize("k8s/examples/gitops/example-pull-https.yaml");
        for (int i = 0; i < 200; i++) {
            var resource = new GitOpsValidateHmacSecretResource();
            var secret = resource.desired(registry, mockContext(Set.of()));
            var value = secret.getData().get(GitOps.HMAC_SECRET_DATA_KEY);
            var afterOneDecode = new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
            assertThat(afterOneDecode).doesNotContain("\0");
        }
    }


    @SuppressWarnings("unchecked")
    private Context<ApicurioRegistry3> mockContext(Set<Secret> secondarySecrets) {
        var context = mock(Context.class);
        when(context.getSecondaryResources(eq(Secret.class))).thenReturn(secondarySecrets);
        return context;
    }

    private ApicurioRegistry3 deserialize(String path) {
        return ResourceFactory.deserialize(path, ApicurioRegistry3.class, CLASS_LOADER);
    }
}
