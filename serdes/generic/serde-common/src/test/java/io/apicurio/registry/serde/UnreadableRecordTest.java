package io.apicurio.registry.serde;

import io.apicurio.registry.resolver.DefaultSchemaResolver;
import io.apicurio.registry.resolver.ParsedSchema;
import io.apicurio.registry.resolver.SchemaParser;
import io.apicurio.registry.resolver.client.RegistryClientFacade;
import io.apicurio.registry.resolver.client.RegistryVersionCoordinates;
import io.apicurio.registry.resolver.data.Record;
import io.apicurio.registry.resolver.strategy.ArtifactReference;
import io.apicurio.registry.rest.client.models.ContractRule;
import io.apicurio.registry.rest.client.models.ContractRuleKind;
import io.apicurio.registry.rest.client.models.ContractRuleMode;
import io.apicurio.registry.rest.client.models.ContractRuleOnFailure;
import io.apicurio.registry.rest.client.models.ContractRuleSet;
import io.apicurio.registry.serde.config.SerdeConfig;
import io.apicurio.registry.serde.fallback.FallbackArtifactProvider;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A record the deserializer cannot read (its schema cannot be resolved or its payload cannot be decoded)
 * fails the read by default, and is skipped ({@code null} is returned) with
 * {@code apicurio.registry.deserializer.on-error=skip}, so that it does not block its partition.
 */
class UnreadableRecordTest {

    private static final String TOPIC = "orders";
    private static final long KNOWN_GLOBAL_ID = 42;
    private static final long DELETED_GLOBAL_ID = 99;
    private static final Map<String, Object> ORDER = Map.of("orderId", "ORD-1");

    /** Global IDs whose schema the registry was asked for, in order. */
    private final List<Long> schemaLookups = new ArrayList<>();
    private ContractRuleSet ruleset;

    private RegistryClientFacade facade() {
        return (RegistryClientFacade) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{RegistryClientFacade.class}, (proxy, method, args) -> {
                    String name = method.getName();
                    if (name.equals("getSchemaByGlobalId") || name.equals("getSchemaBytesByGlobalId")) {
                        long globalId = (Long) args[0];
                        schemaLookups.add(globalId);
                        if (globalId != KNOWN_GLOBAL_ID) {
                            throw new IllegalStateException("No artifact with global ID " + globalId);
                        }
                        return name.equals("getSchemaByGlobalId") ? "schema"
                                : "schema".getBytes(StandardCharsets.UTF_8);
                    }
                    return switch (name) {
                        case "getReferencesByGlobalId" -> List.of();
                        case "getVersionCoordinatesByGlobalId" -> RegistryVersionCoordinates.create(
                                KNOWN_GLOBAL_ID, 7L, "default", TOPIC + "-value", "1");
                        case "getGlobalContractRuleset", "getContractRuleset" -> null;
                        case "getVersionContractRuleset" -> ruleset;
                        case "toString" -> "fake facade";
                        default -> throw new UnsupportedOperationException(name);
                    };
                });
    }

    /** Reads {@link #ORDER}, or fails as a corrupted payload would when the first data byte is 0x7F. */
    private static final class MapDeserializer extends AbstractDeserializer<String, Map<String, Object>> {

        MapDeserializer(RegistryClientFacade facade) {
            super(facade, new DefaultSchemaResolver<>());
        }

        @Override
        protected Map<String, Object> readData(ParsedSchema<String> schema, ByteBuffer buffer, int start,
                int length) {
            if (length > 0 && buffer.array()[start] == 0x7F) {
                throw new IllegalArgumentException("Malformed data: length is negative");
            }
            return ORDER;
        }

        @Override
        public SchemaParser<String, Map<String, Object>> schemaParser() {
            return new SchemaParser<>() {
                @Override
                public String artifactType() {
                    return "JSON";
                }

                @Override
                public String parseSchema(byte[] rawSchema, Map<String, ParsedSchema<String>> resolvedReferences) {
                    return new String(rawSchema, StandardCharsets.UTF_8);
                }

                @Override
                public ParsedSchema<String> getSchemaFromData(Record<Map<String, Object>> data) {
                    return null;
                }

                @Override
                public ParsedSchema<String> getSchemaFromData(Record<Map<String, Object>> data,
                        boolean dereference) {
                    return null;
                }
            };
        }
    }

    private MapDeserializer deserializer(Map<String, Object> extraConfig) {
        Map<String, Object> config = new HashMap<>();
        config.put(SerdeConfig.REGISTRY_URL, "http://localhost:1/apis/registry/v3");
        config.put(SerdeConfig.USE_ID, "globalId");
        config.putAll(extraConfig);
        MapDeserializer deserializer = new MapDeserializer(facade());
        deserializer.configure(new SerdeConfig(config), false);
        return deserializer;
    }

    private MapDeserializer skipping() {
        return deserializer(Map.of(SerdeConfig.DESERIALIZER_ON_ERROR, "skip"));
    }

    /** A payload with the magic byte, a 4-byte global ID and one data byte. */
    private static byte[] payload(long globalId, byte dataByte) {
        return ByteBuffer.allocate(6).put(BaseSerde.MAGIC_BYTE).putInt((int) globalId).put(dataByte).array();
    }

    @Test
    void testUnresolvableSchemaFailsTheReadByDefault() {
        MapDeserializer deserializer = deserializer(Map.of());

        RuntimeException e = assertThrows(RuntimeException.class,
                () -> deserializer.deserializeData(TOPIC, payload(DELETED_GLOBAL_ID, (byte) 1)));
        assertEquals("No artifact with global ID 99", rootCause(e).getMessage());

        MapDeserializer explicitFail = deserializer(Map.of(SerdeConfig.DESERIALIZER_ON_ERROR, "FAIL"));
        RuntimeException explicit = assertThrows(RuntimeException.class,
                () -> explicitFail.deserializeData(TOPIC, payload(DELETED_GLOBAL_ID, (byte) 1)));
        assertEquals("No artifact with global ID 99", rootCause(explicit).getMessage());
    }

    @Test
    void testUnresolvableSchemaIsSkippedAndTheNextRecordIsRead() {
        MapDeserializer deserializer = skipping();

        assertNull(deserializer.deserializeData(TOPIC, payload(DELETED_GLOBAL_ID, (byte) 1)));
        assertSame(ORDER, deserializer.deserializeData(TOPIC, payload(KNOWN_GLOBAL_ID, (byte) 1)));

        // The failure is not cached: the unresolvable ID is looked up again, the resolved one only once
        assertNull(deserializer.deserializeData(TOPIC, payload(DELETED_GLOBAL_ID, (byte) 1)));
        assertSame(ORDER, deserializer.deserializeData(TOPIC, payload(KNOWN_GLOBAL_ID, (byte) 1)));
        assertEquals(1, schemaLookups.stream().filter(id -> id == KNOWN_GLOBAL_ID).count());
        assertEquals(2, schemaLookups.stream().filter(id -> id == DELETED_GLOBAL_ID).count());
    }

    @Test
    void testRecordWithoutSchemaReferenceIsSkipped() {
        // A record written with the ID in headers, read by a consumer that does not read headers: no magic
        // byte, and no reference to resolve
        MapDeserializer deserializer = skipping();

        assertNull(deserializer.deserializeData(TOPIC, new byte[] {2, 4, 6}));
        assertNull(deserializer.readData(TOPIC, new byte[] {2, 4, 6}, null));
        assertNull(deserializer.readData(TOPIC, new byte[] {2, 4, 6}, ArtifactReference.builder().build()));

        MapDeserializer failing = deserializer(Map.of());
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> failing.deserializeData(TOPIC, new byte[] {2, 4, 6}));
        assertEquals("Unknown magic byte!", e.getMessage());
    }

    @Test
    void testUndecodablePayloadIsSkipped() {
        MapDeserializer deserializer = skipping();

        assertNull(deserializer.deserializeData(TOPIC, payload(KNOWN_GLOBAL_ID, (byte) 0x7F)));
        assertNull(deserializer.readData(TOPIC, new byte[] {0x7F},
                ArtifactReference.builder().globalId(KNOWN_GLOBAL_ID).build()));
        assertSame(ORDER, deserializer.deserializeData(TOPIC, payload(KNOWN_GLOBAL_ID, (byte) 1)));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> deserializer(Map.of()).deserializeData(TOPIC, payload(KNOWN_GLOBAL_ID, (byte) 0x7F)));
        assertEquals("Malformed data: length is negative", e.getMessage());
    }

    @Test
    void testFallbackArtifactIsUsedBeforeSkipping() {
        MapDeserializer deserializer = deserializer(Map.of(SerdeConfig.DESERIALIZER_ON_ERROR, "skip",
                SerdeConfig.FALLBACK_ARTIFACT_PROVIDER, (FallbackArtifactProvider) (topic, data) -> ArtifactReference
                        .builder().globalId(KNOWN_GLOBAL_ID).build()));

        assertSame(ORDER, deserializer.deserializeData(TOPIC, payload(DELETED_GLOBAL_ID, (byte) 1)));
        assertEquals(List.of(DELETED_GLOBAL_ID, KNOWN_GLOBAL_ID), schemaLookups);
    }

    @Test
    void testContractRuleViolationIsNotSkipped() {
        ContractRule rule = new ContractRule();
        rule.setName("order-id-is-long");
        rule.setKind(ContractRuleKind.CONDITION);
        rule.setType("CEL");
        rule.setMode(ContractRuleMode.READ);
        rule.setExpr("size(orderId) > 10");
        rule.setOnFailure(ContractRuleOnFailure.ERROR);
        ruleset = new ContractRuleSet();
        ruleset.setDomainRules(List.of(rule));

        MapDeserializer deserializer = deserializer(Map.of(SerdeConfig.DESERIALIZER_ON_ERROR, "skip",
                SerdeConfig.CONTRACT_RULES_ENABLED, "true"));

        ContractRuleViolationException e = assertThrows(ContractRuleViolationException.class,
                () -> deserializer.deserializeData(TOPIC, payload(KNOWN_GLOBAL_ID, (byte) 1)));
        assertEquals("order-id-is-long", e.getViolations().get(0).getRuleName());
    }

    @Test
    void testInvalidOnErrorValueIsRejected() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> deserializer(Map.of(SerdeConfig.DESERIALIZER_ON_ERROR, "ignore")));
        assertEquals("Invalid value for apicurio.registry.deserializer.on-error: 'ignore'. "
                + "Expected 'fail' or 'skip'.", e.getMessage());
    }

    private static Throwable rootCause(Throwable e) {
        Throwable cause = e;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause;
    }
}
