package io.apicurio.registry.serde.kafka;

import io.apicurio.registry.resolver.DefaultSchemaResolver;
import io.apicurio.registry.resolver.ParsedSchema;
import io.apicurio.registry.resolver.SchemaParser;
import io.apicurio.registry.resolver.client.RegistryClientFacade;
import io.apicurio.registry.resolver.data.Record;
import io.apicurio.registry.serde.AbstractDeserializer;
import io.apicurio.registry.serde.config.SerdeConfig;
import io.apicurio.registry.serde.kafka.config.KafkaSerdeConfig;
import io.apicurio.registry.serde.kafka.headers.KafkaSerdeHeaders;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Issue #8891: a headers-mode record read by a consumer with headers disabled is skipped with on-error=skip.
 */
class KafkaDeserializerSkipTest {

    private static final String TOPIC = "orders";
    private static final long GLOBAL_ID = 42;

    /** Payload without magic byte, as written in headers mode. */
    private static final byte[] HEADERS_MODE_PAYLOAD = {0x0A, 'O', 'R', 'D', '-', '1'};

    private static RegistryClientFacade facade() {
        return (RegistryClientFacade) Proxy.newProxyInstance(KafkaDeserializerSkipTest.class.getClassLoader(),
                new Class<?>[]{RegistryClientFacade.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getSchemaByGlobalId" -> "schema";
                    case "getSchemaBytesByGlobalId" -> "schema".getBytes(StandardCharsets.UTF_8);
                    case "getReferencesByGlobalId" -> List.of();
                    case "toString" -> "fake facade";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static final class StringDeserializer extends AbstractDeserializer<String, String> {

        StringDeserializer() {
            super(facade(), new DefaultSchemaResolver<>());
        }

        @Override
        protected String readData(ParsedSchema<String> schema, ByteBuffer buffer, int start, int length) {
            return new String(buffer.array(), start, length, StandardCharsets.UTF_8);
        }

        @Override
        public SchemaParser<String, String> schemaParser() {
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
                    return null;
                }

                @Override
                public ParsedSchema<String> getSchemaFromData(Record<String> data, boolean dereference) {
                    return null;
                }
            };
        }
    }

    private static KafkaDeserializer<String, String> consumerDeserializer(boolean headersEnabled, String onError) {
        Map<String, Object> config = new HashMap<>();
        config.put(SerdeConfig.REGISTRY_URL, "http://localhost:1/apis/registry/v3");
        config.put(KafkaSerdeConfig.ENABLE_HEADERS, String.valueOf(headersEnabled));
        if (onError != null) {
            config.put(SerdeConfig.DESERIALIZER_ON_ERROR, onError);
        }
        KafkaDeserializer<String, String> deserializer = new KafkaDeserializer<>(new StringDeserializer()) {
        };
        deserializer.configure(config, false);
        return deserializer;
    }

    private static RecordHeaders producerHeaders() {
        RecordHeaders headers = new RecordHeaders();
        headers.add(KafkaSerdeHeaders.HEADER_VALUE_GLOBAL_ID, ByteBuffer.allocate(8).putLong(GLOBAL_ID).array());
        return headers;
    }

    @Test
    void testHeadersModeRecordIsSkippedByAConsumerThatDoesNotReadHeaders() {
        try (KafkaDeserializer<String, String> deserializer = consumerDeserializer(false, "skip")) {
            assertNull(deserializer.deserialize(TOPIC, producerHeaders(), HEADERS_MODE_PAYLOAD));
            // Redelivered: skipped again
            assertNull(deserializer.deserialize(TOPIC, producerHeaders(), HEADERS_MODE_PAYLOAD));
        }
    }

    @Test
    void testHeadersModeRecordFailsAConsumerThatDoesNotReadHeadersByDefault() {
        try (KafkaDeserializer<String, String> deserializer = consumerDeserializer(false, null)) {
            IllegalStateException e = assertThrows(IllegalStateException.class,
                    () -> deserializer.deserialize(TOPIC, producerHeaders(), HEADERS_MODE_PAYLOAD));
            assertEquals("artifact reference cannot be null", e.getMessage());
        }
    }

    @Test
    void testRecordWithMalformedSchemaHeaderIsSkipped() {
        RecordHeaders malformed = new RecordHeaders();
        malformed.add(KafkaSerdeHeaders.HEADER_VALUE_GLOBAL_ID, new byte[] {0, 42});

        try (KafkaDeserializer<String, String> deserializer = consumerDeserializer(true, "skip")) {
            assertNull(deserializer.deserialize(TOPIC, malformed, HEADERS_MODE_PAYLOAD));
        }
        try (KafkaDeserializer<String, String> deserializer = consumerDeserializer(true, null)) {
            assertThrows(BufferUnderflowException.class,
                    () -> deserializer.deserialize(TOPIC, malformed, HEADERS_MODE_PAYLOAD));
        }
    }

    @Test
    void testRecordWithoutMagicByteOrHeadersIsSkipped() {
        try (KafkaDeserializer<String, String> deserializer = consumerDeserializer(false, "skip")) {
            assertNull(deserializer.deserialize(TOPIC, null, HEADERS_MODE_PAYLOAD));
        }
        try (KafkaDeserializer<String, String> deserializer = consumerDeserializer(false, null)) {
            IllegalStateException e = assertThrows(IllegalStateException.class,
                    () -> deserializer.deserialize(TOPIC, null, HEADERS_MODE_PAYLOAD));
            assertEquals("Headers cannot be null", e.getMessage());
        }
    }

    @Test
    void testHeadersModeRecordIsReadByAConsumerThatReadsHeaders() {
        try (KafkaDeserializer<String, String> deserializer = consumerDeserializer(true, "skip")) {
            assertEquals(new String(HEADERS_MODE_PAYLOAD, StandardCharsets.UTF_8),
                    deserializer.deserialize(TOPIC, producerHeaders(), HEADERS_MODE_PAYLOAD));
        }
    }
}
