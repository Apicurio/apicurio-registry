package io.apicurio.registry.operator.utils;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;
import tools.jackson.datatype.jsonorg.JsonOrgModule;
import io.apicurio.registry.operator.OperatorException;
import io.fabric8.kubernetes.api.model.HasMetadata;
import org.json.JSONObject;

import java.util.HashMap;

import static tools.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES;

public class Mapper {

    private static final ObjectMapper MAPPER;

    public static final ObjectMapper YAML_MAPPER;

    static {
        // java.time support is built into Jackson 3. FAIL_ON_UNKNOWN_PROPERTIES is off by default in
        // Jackson 3, so it is enabled explicitly.
        MAPPER = JsonMapper.builder()
                .addModule(new JsonOrgModule())
                .enable(FAIL_ON_UNKNOWN_PROPERTIES)
                .build();

        YAML_MAPPER = YAMLMapper.builder()
                .addModule(new JsonOrgModule())
                .enable(FAIL_ON_UNKNOWN_PROPERTIES)
                .build();
    }

    public static String toYAML(Object value) {
        try {
            return YAML_MAPPER.writeValueAsString(value);
        } catch (JacksonException e) {
            throw new OperatorException(e);
        }
    }

    @SuppressWarnings("unchecked")
    public static <T> T copy(T original) {
        try {
            var serialized = MAPPER.writeValueAsString(original);
            return MAPPER.readValue(serialized, (Class<T>) original.getClass());
        } catch (JacksonException e) {
            throw new OperatorException(e);
        }
    }

    /**
     * Similar to {@link Mapper#copy(Object)}, but intended specifically for Kubernetes resources.
     * After copying, the copy is sanitized from data that would interfere with using the copy as a "new" resource
     * in a create operation.
     */
    @SuppressWarnings("unchecked")
    public static <T extends HasMetadata> T copyAsNew(T original) {
        try {
            var serialized = MAPPER.writeValueAsString(original);
            var raw = MAPPER.readValue(serialized, JSONObject.class);
            raw.remove("status");
            serialized = MAPPER.writeValueAsString(raw);
            var r = MAPPER.readValue(serialized, (Class<T>) original.getClass());
            r.getMetadata().setAnnotations(new HashMap<>());
            r.getMetadata().setGeneration(null);
            r.getMetadata().setResourceVersion(null);
            return r;
        } catch (JacksonException e) {
            throw new OperatorException(e);
        }
    }
}
