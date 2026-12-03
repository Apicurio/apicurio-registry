package io.apicurio.registry.serde.config;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import static io.apicurio.registry.serde.config.SerdeConfig.DESERIALIZER_ON_ERROR;
import static io.apicurio.registry.serde.config.SerdeConfig.DESERIALIZER_ON_ERROR_DEFAULT;
import static io.apicurio.registry.serde.config.SerdeConfig.DESERIALIZER_ON_ERROR_FAIL;
import static io.apicurio.registry.serde.config.SerdeConfig.DESERIALIZER_ON_ERROR_SKIP;
import static io.apicurio.registry.serde.config.SerdeConfig.FALLBACK_ARTIFACT_PROVIDER;
import static io.apicurio.registry.serde.config.SerdeConfig.FALLBACK_ARTIFACT_PROVIDER_DEFAULT;
import static java.util.Map.entry;

public class SerdeDeserializerConfig extends SerdeConfig {

    public SerdeDeserializerConfig(Map<String, ?> originals) {
        Map<String, Object> joint = new HashMap<>(getDefaults());
        joint.putAll(originals);
        this.originals = joint;
    }

    private static final Map<String, Object> DEFAULTS = Map.ofEntries(
            entry(FALLBACK_ARTIFACT_PROVIDER, FALLBACK_ARTIFACT_PROVIDER_DEFAULT),
            entry(DESERIALIZER_ON_ERROR, DESERIALIZER_ON_ERROR_DEFAULT));

    public Object getFallbackArtifactProvider() {
        return this.getObject(FALLBACK_ARTIFACT_PROVIDER);
    }

    /**
     * Whether records that cannot be read are skipped ({@code null} is returned) rather than failing the
     * deserialization. See {@link SerdeConfig#DESERIALIZER_ON_ERROR}.
     *
     * @throws IllegalArgumentException if the configured value is neither {@code fail} nor {@code skip}
     */
    public boolean skipUnreadableRecords() {
        String value = String.valueOf(this.getObject(DESERIALIZER_ON_ERROR)).trim().toLowerCase(Locale.ROOT);
        return switch (value) {
            case DESERIALIZER_ON_ERROR_SKIP -> true;
            case DESERIALIZER_ON_ERROR_FAIL -> false;
            default -> throw new IllegalArgumentException("Invalid value for " + DESERIALIZER_ON_ERROR + ": '"
                    + value + "'. Expected '" + DESERIALIZER_ON_ERROR_FAIL + "' or '"
                    + DESERIALIZER_ON_ERROR_SKIP + "'.");
        };
    }

    @Override
    protected Map<String, ?> getDefaults() {
        Map<String, Object> joint = new HashMap<>(super.getDefaults());
        joint.putAll(DEFAULTS);
        return joint;
    }
}
