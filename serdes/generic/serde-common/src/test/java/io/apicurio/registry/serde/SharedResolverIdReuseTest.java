package io.apicurio.registry.serde;

import io.apicurio.registry.resolver.DefaultSchemaResolver;
import io.apicurio.registry.resolver.ParsedSchema;
import io.apicurio.registry.resolver.ParsedSchemaImpl;
import io.apicurio.registry.resolver.SchemaParser;
import io.apicurio.registry.resolver.SchemaResolver;
import io.apicurio.registry.resolver.client.RegistryClientFacade;
import io.apicurio.registry.resolver.client.RegistryVersionCoordinates;
import io.apicurio.registry.resolver.data.Record;
import io.apicurio.registry.resolver.strategy.ArtifactReference;
import io.apicurio.registry.serde.config.IdOption;
import io.apicurio.registry.serde.config.SerdeConfig;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Regression tests for a serializer and deserializer sharing one {@link SchemaResolver}:
 * a deserializer lookup by one ID type must not be reused via the content index by a serializer writing
 * the other ID type, which would otherwise emit ID 0 (#11249).
 */
class SharedResolverIdReuseTest {

    private static final String TOPIC = "orders";
    private static final String SCHEMA = "{\"type\":\"record\",\"name\":\"Order\",\"fields\":[]}";
    private static final long GLOBAL_ID = 42L;
    private static final long CONTENT_ID = 7L;

    @Test
    void deserializerByContentIdThenSerializerWithGlobalIdDoesNotWriteZero() {
        AtomicInteger searchCalls = new AtomicInteger();
        RegistryClientFacade facade = facade(searchCalls);
        DefaultSchemaResolver<String, String> sharedResolver = new DefaultSchemaResolver<>(facade);

        TestDeserializer deserializer = new TestDeserializer(sharedResolver);
        deserializer.configure(config(IdOption.contentId), false);

        TestSerializer serializer = new TestSerializer(sharedResolver);
        serializer.configure(config(IdOption.globalId), false);

        assertEquals("payload", deserializer.deserializeData(TOPIC, wireMessage(CONTENT_ID, "payload")));

        byte[] serialized1 = serializer.serializeData(TOPIC, "payload");
        assertEquals(1, searchCalls.get());
        assertEquals(GLOBAL_ID, readWrittenId(serialized1));

        // Second serialize hits contentIndex using the complete result loaded above
        byte[] serialized2 = serializer.serializeData(TOPIC, "payload");
        assertEquals(1, searchCalls.get());
        assertEquals(GLOBAL_ID, readWrittenId(serialized2));
    }

    @Test
    void deserializerByGlobalIdThenSerializerWithContentIdDoesNotWriteZero() {
        AtomicInteger searchCalls = new AtomicInteger();
        RegistryClientFacade facade = facade(searchCalls);
        DefaultSchemaResolver<String, String> sharedResolver = new DefaultSchemaResolver<>(facade);

        TestDeserializer deserializer = new TestDeserializer(sharedResolver);
        deserializer.configure(config(IdOption.globalId), false);

        TestSerializer serializer = new TestSerializer(sharedResolver);
        serializer.configure(config(IdOption.contentId), false);

        assertEquals("payload", deserializer.deserializeData(TOPIC, wireMessage(GLOBAL_ID, "payload")));

        byte[] serialized1 = serializer.serializeData(TOPIC, "payload");
        assertEquals(1, searchCalls.get());
        assertEquals(CONTENT_ID, readWrittenId(serialized1));

        // Second serialize hits contentIndex using the complete result loaded above
        byte[] serialized2 = serializer.serializeData(TOPIC, "payload");
        assertEquals(1, searchCalls.get());
        assertEquals(CONTENT_ID, readWrittenId(serialized2));
    }

    @Test
    void idHandlersRejectMissingOrZeroIds() {
        for (IdHandler handler : List.of(new Default4ByteIdHandler(), new Legacy8ByteIdHandler())) {
            handler.configure(Map.of(SerdeConfig.USE_ID, IdOption.globalId.name()), false);
            assertRejectsWrite(handler, ArtifactReference.builder().contentId(CONTENT_ID).build());
            assertRejectsWrite(handler, ArtifactReference.builder().globalId(0L).contentId(CONTENT_ID).build());

            handler.configure(Map.of(SerdeConfig.USE_ID, IdOption.contentId.name()), false);
            assertRejectsWrite(handler, ArtifactReference.builder().globalId(GLOBAL_ID).build());
            assertRejectsWrite(handler, ArtifactReference.builder().globalId(GLOBAL_ID).contentId(0L).build());
        }
    }

    private static void assertRejectsWrite(IdHandler handler, ArtifactReference ref) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertThrows(IllegalStateException.class, () -> handler.writeId(ref, out));
        ByteBuffer buffer = ByteBuffer.allocate(handler.idSize());
        assertThrows(IllegalStateException.class, () -> handler.writeId(ref, buffer));
    }

    private static SerdeConfig config(IdOption idOption) {
        Map<String, Object> map = new HashMap<>();
        map.put(SerdeConfig.REGISTRY_URL, "http://localhost:1/apis/registry/v3");
        map.put(SerdeConfig.AUTO_REGISTER_ARTIFACT, false);
        map.put(SerdeConfig.FIND_LATEST_ARTIFACT, false);
        map.put(SerdeConfig.USE_ID, idOption.name());
        return new SerdeConfig(map);
    }

    private static byte[] wireMessage(long id, String payload) {
        byte[] body = payload.getBytes(StandardCharsets.UTF_8);
        return ByteBuffer.allocate(1 + 4 + body.length)
                .put(BaseSerde.MAGIC_BYTE)
                .putInt((int) id)
                .put(body)
                .array();
    }

    private static long readWrittenId(byte[] wireBytes) {
        ByteBuffer buf = ByteBuffer.wrap(wireBytes);
        assertEquals(BaseSerde.MAGIC_BYTE, buf.get());
        return buf.getInt();
    }

    private static RegistryClientFacade facade(AtomicInteger searchCalls) {
        return (RegistryClientFacade) Proxy.newProxyInstance(SharedResolverIdReuseTest.class.getClassLoader(),
                new Class<?>[] {RegistryClientFacade.class}, (proxy, method, args) -> {
                    String name = method.getName();
                    if ("searchVersionsByContent".equals(name)) {
                        searchCalls.incrementAndGet();
                        return List.of(RegistryVersionCoordinates.create(GLOBAL_ID, CONTENT_ID,
                                "default", TOPIC + "-value", "1"));
                    }
                    return switch (name) {
                        case "getSchemaByGlobalId" -> SCHEMA;
                        case "getSchemaBytesByContentId", "getSchemaBytesByGlobalId" ->
                            SCHEMA.getBytes(StandardCharsets.UTF_8);
                        case "getReferencesByContentId", "getReferencesByGlobalId" -> List.of();
                        case "supportsDereferencedContentLookups" -> true;
                        case "toString" -> "fake facade";
                        default -> throw new UnsupportedOperationException(name);
                    };
                });
    }

    private static SchemaParser<String, String> testParser() {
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
            public ParsedSchema<String> getSchemaFromData(Record<String> data) {
                return getSchemaFromData(data, false);
            }

            @Override
            public ParsedSchema<String> getSchemaFromData(Record<String> data, boolean dereference) {
                byte[] bytes = SCHEMA.getBytes(StandardCharsets.UTF_8);
                return new ParsedSchemaImpl<String>().setParsedSchema(SCHEMA).setRawSchema(bytes);
            }
        };
    }

    private static final class TestSerializer extends AbstractSerializer<String, String> {
        TestSerializer(SchemaResolver<String, String> resolver) {
            super(resolver);
        }

        @Override
        public SchemaParser<String, String> schemaParser() {
            return testParser();
        }

        @Override
        public void serializeData(ParsedSchema<String> schema, String data, OutputStream out) {
            try {
                out.write(data.getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }
    }

    private static final class TestDeserializer extends AbstractDeserializer<String, String> {
        TestDeserializer(SchemaResolver<String, String> resolver) {
            super(resolver);
        }

        @Override
        public SchemaParser<String, String> schemaParser() {
            return testParser();
        }

        @Override
        protected String readData(ParsedSchema<String> schema, ByteBuffer buffer, int start, int length) {
            return new String(buffer.array(), start, length, StandardCharsets.UTF_8);
        }
    }
}
