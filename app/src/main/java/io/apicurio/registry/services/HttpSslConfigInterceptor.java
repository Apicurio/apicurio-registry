package io.apicurio.registry.services;

import io.smallrye.config.ConfigSourceInterceptor;
import io.smallrye.config.ConfigSourceInterceptorContext;
import io.smallrye.config.ConfigValue;
import jakarta.annotation.Priority;

import java.util.Map;

@Priority(102)
public class HttpSslConfigInterceptor implements ConfigSourceInterceptor {

    // HTTPS can be configured with the legacy quarkus.http.ssl.* properties or with the default
    // configuration of the Quarkus TLS registry (quarkus.tls.*, as the operator does), so the
    // aliases apply to both.
    private static final Map<String, String> QUARKUS_TO_APICURIO = Map.ofEntries(
        Map.entry("quarkus.http.ssl.protocols", "apicurio.http.ssl.protocols"),
        Map.entry("quarkus.http.ssl.cipher-suites", "apicurio.http.ssl.cipher-suites"),
        Map.entry("quarkus.management.ssl.protocols", "apicurio.http.ssl.protocols"),
        Map.entry("quarkus.management.ssl.cipher-suites", "apicurio.http.ssl.cipher-suites"),
        Map.entry("quarkus.tls.protocols", "apicurio.http.ssl.protocols"),
        Map.entry("quarkus.tls.cipher-suites", "apicurio.http.ssl.cipher-suites")
    );

    @Override
    public ConfigValue getValue(ConfigSourceInterceptorContext context, String name) {
        String apicurioName = QUARKUS_TO_APICURIO.get(name);
        if (apicurioName == null) {
            return context.proceed(name);
        }

        // If the quarkus property is already explicitly set, respect it
        ConfigValue existing = context.proceed(name);
        if (existing != null && existing.getValue() != null 
                && !existing.getValue().isBlank()
                && !isDefaultValue(existing)) {
            return existing;
        }

        // Check for the apicurio equivalent
        ConfigValue apicurioValue = context.proceed(apicurioName);
        if (apicurioValue != null && apicurioValue.getValue() != null 
                && !apicurioValue.getValue().isBlank()) {
            return ConfigValue.builder()
                    .withName(name)
                    .withValue(apicurioValue.getValue())
                    .withConfigSourceName(apicurioValue.getConfigSourceName())
                    .withConfigSourceOrdinal(apicurioValue.getConfigSourceOrdinal())
                    .build();
        }

        // No override — return whatever the chain resolves (preserves JVM defaults)
        return existing;
    }

    private boolean isDefaultValue(ConfigValue value) {
        if (value == null) {
            return true;
        }
        return "DefaultValuesConfigSource".equals(value.getConfigSourceName())
                || value.getConfigSourceOrdinal() == Integer.MIN_VALUE;
    }
}
