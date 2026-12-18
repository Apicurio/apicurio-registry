package io.apicurio.registry.operator.unit;

import io.apicurio.registry.operator.api.v1.ApicurioRegistry3;
import io.apicurio.registry.operator.api.v1.spec.KafkaSqlAuthSpec;
import io.apicurio.registry.operator.api.v1.spec.SecretKeyRef;
import io.apicurio.registry.operator.feat.KafkaSqlAuth;
import io.fabric8.kubernetes.api.model.EnvVar;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;

import static io.apicurio.registry.operator.EnvironmentVariables.APICURIO_KAFKASQL_SECURITY_SASL_CLIENT_SECRET;
import static io.apicurio.registry.operator.EnvironmentVariables.APICURIO_KAFKASQL_SECURITY_SASL_ENABLED;
import static org.assertj.core.api.Assertions.assertThat;

public class KafkaSqlAuthTest {

    @Test
    public void testAuthWithoutEnabledIsNotConfigured() {
        var primary = registryWithAuth(null);
        var env = new LinkedHashMap<String, EnvVar>();

        assertThat(KafkaSqlAuth.configureKafkaSQLOauth(primary, env)).isTrue();
        assertThat(env).doesNotContainKeys(APICURIO_KAFKASQL_SECURITY_SASL_ENABLED,
                APICURIO_KAFKASQL_SECURITY_SASL_CLIENT_SECRET);
    }

    @Test
    public void testAuthEnabledIsConfigured() {
        var primary = registryWithAuth(true);
        var env = new LinkedHashMap<String, EnvVar>();

        assertThat(KafkaSqlAuth.configureKafkaSQLOauth(primary, env)).isTrue();
        assertThat(env.get(APICURIO_KAFKASQL_SECURITY_SASL_ENABLED).getValue()).isEqualTo("true");
        assertThat(env.get(APICURIO_KAFKASQL_SECURITY_SASL_CLIENT_SECRET).getValueFrom().getSecretKeyRef()
                .getName()).isEqualTo("my-secret");
    }

    private static ApicurioRegistry3 registryWithAuth(Boolean enabled) {
        var primary = new ApicurioRegistry3();
        primary.withSpec().withApp().withStorage().withKafkasql().setAuth(KafkaSqlAuthSpec.builder()
                .enabled(enabled)
                .clientIdRef(SecretKeyRef.builder().name("my-secret").key("client-id").build())
                .clientSecretRef(SecretKeyRef.builder().name("my-secret").key("password").build())
                .build());
        return primary;
    }
}
