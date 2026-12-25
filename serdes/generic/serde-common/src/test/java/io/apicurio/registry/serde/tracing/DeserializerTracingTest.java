package io.apicurio.registry.serde.tracing;

import io.apicurio.registry.resolver.ParsedSchema;
import io.apicurio.registry.resolver.ParsedSchemaImpl;
import io.apicurio.registry.resolver.SchemaLookupResult;
import io.apicurio.registry.resolver.SchemaParser;
import io.apicurio.registry.resolver.SchemaResolver;
import io.apicurio.registry.resolver.client.RegistryClientFacade;
import io.apicurio.registry.resolver.data.Record;
import io.apicurio.registry.resolver.strategy.ArtifactReference;
import io.apicurio.registry.resolver.strategy.ArtifactReferenceResolverStrategy;
import io.apicurio.registry.serde.AbstractDeserializer;
import io.apicurio.registry.serde.Default4ByteIdHandler;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A payload whose schema comes from the record headers (no ID prefix) is traced like one with an ID
 * prefix, and a schema lookup that misses the cache gets its own span.
 */
class DeserializerTracingTest {

    private InMemorySpanExporter spanExporter;
    private final AtomicInteger lookups = new AtomicInteger();
    private final ArtifactReference reference = ArtifactReference.builder().globalId(42L).build();
    private StringDeserializer deserializer;
    private boolean failFirstLookup;
    private RuntimeException lookupFailure;

    @BeforeEach
    void setUp() {
        GlobalOpenTelemetry.resetForTest();
        spanExporter = InMemorySpanExporter.create();
        OpenTelemetrySdk.builder()
                .setTracerProvider(SdkTracerProvider.builder()
                        .addSpanProcessor(SimpleSpanProcessor.create(spanExporter)).build())
                .buildAndRegisterGlobal();
        deserializer = new StringDeserializer(new StubResolver());
    }

    @AfterEach
    void tearDown() {
        GlobalOpenTelemetry.resetForTest();
    }

    @Test
    void headerPathIsTracedAndOnlyACacheMissResolves() {
        byte[] data = "hello".getBytes(StandardCharsets.UTF_8);

        assertEquals("hello", deserializer.readData("orders", data, reference));
        List<SpanData> first = spanExporter.getFinishedSpanItems();
        assertEquals(List.of("serde.resolve_schema", "serde.deserialize"), first.stream().map(SpanData::getName).toList());
        SpanData resolve = first.get(0);
        SpanData deserialize = first.get(1);
        assertEquals(deserialize.getSpanContext().getSpanId(), resolve.getParentSpanId());
        assertEquals("deserialize", resolve.getAttributes().get(AttributeKey.stringKey(SerDesAttributes.OPERATION)));
        assertEquals("orders", deserialize.getAttributes().get(AttributeKey.stringKey(SerDesAttributes.TOPIC)));
        assertEquals(5L, deserialize.getAttributes().get(AttributeKey.longKey(SerDesAttributes.DATA_SIZE)));
        assertEquals(false, deserialize.getAttributes().get(AttributeKey.booleanKey(SerDesAttributes.CACHE_HIT)));
        assertEquals("OrderEvent", deserialize.getAttributes().get(AttributeKey.stringKey(SerDesAttributes.ARTIFACT_ID)));
        assertEquals("default", deserialize.getAttributes().get(AttributeKey.stringKey(SerDesAttributes.GROUP_ID)));
        assertEquals("1", deserialize.getAttributes().get(AttributeKey.stringKey(SerDesAttributes.VERSION)));

        spanExporter.reset();
        assertEquals("hello", deserializer.readData("orders", data, reference));
        List<SpanData> second = spanExporter.getFinishedSpanItems();
        assertEquals(List.of("serde.deserialize"), second.stream().map(SpanData::getName).toList());
        assertEquals(true, second.get(0).getAttributes().get(AttributeKey.booleanKey(SerDesAttributes.CACHE_HIT)));
        assertEquals(1, lookups.get());
    }

    @Test
    void aFallbackLookupHasItsOwnSpan() {
        failFirstLookup = true;
        deserializer.setFallbackArtifactProvider((topic, data) -> reference);

        assertEquals("hello", deserializer.readData("orders", "hello".getBytes(StandardCharsets.UTF_8),
                ArtifactReference.builder().globalId(7L).build()));
        List<SpanData> spans = spanExporter.getFinishedSpanItems();
        assertEquals(List.of("serde.resolve_schema", "serde.resolve_schema", "serde.deserialize"),
                spans.stream().map(SpanData::getName).toList());
        String deserializeId = spans.get(2).getSpanContext().getSpanId();
        assertEquals(StatusCode.ERROR, spans.get(0).getStatus().getStatusCode());
        assertEquals(StatusCode.OK, spans.get(1).getStatus().getStatusCode());
        assertEquals(deserializeId, spans.get(0).getParentSpanId());
        assertEquals(deserializeId, spans.get(1).getParentSpanId());
    }

    /**
     * {@code AbstractDeserializer.deserializeData} routes every failure through the
     * {@code recoverDeserialization} hook. Only ProtobufDeserializer overrides it; Avro, JSON Schema
     * and any deserializer written outside Registry inherit the default, which rethrows. This pins
     * that default: the original exception must come back out unchanged and {@code serde.deserialize}
     * must still be ERROR. A default that swallowed the failure would turn a dropped record into a
     * successful-looking span, which no other test would catch.
     */
    @Test
    void theDefaultRecoverDeserializationRethrowsAndLeavesTheDeserializeSpanInError() {
        deserializer.getSerdeConfigurer().setIdHandler(new Default4ByteIdHandler());
        lookupFailure = new IllegalStateException("registry unreachable");

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> deserializer.deserializeData("orders", idPrefixed("hello")));

        assertSame(lookupFailure, thrown,
                "The inherited default must rethrow the original exception, not wrap or replace it");
        List<SpanData> spans = spanExporter.getFinishedSpanItems();
        assertEquals(List.of("serde.resolve_schema", "serde.deserialize"),
                spans.stream().map(SpanData::getName).toList());
        assertEquals(StatusCode.ERROR, spans.get(0).getStatus().getStatusCode());
        assertEquals(StatusCode.ERROR, spans.get(1).getStatus().getStatusCode());
        assertEquals(spans.get(1).getSpanContext().getSpanId(), spans.get(0).getParentSpanId());
    }

    /** {@code [0x00 magic][4-byte contentId][payload]} - the Default4ByteIdHandler wire format. */
    private static byte[] idPrefixed(String payload) {
        byte[] body = payload.getBytes(StandardCharsets.UTF_8);
        return ByteBuffer.allocate(1 + Integer.BYTES + body.length)
                .put((byte) 0x00).putInt(42).put(body).array();
    }

    private static final class StringDeserializer extends AbstractDeserializer<String, String> {
        StringDeserializer(SchemaResolver<String, String> resolver) {
            super(resolver);
        }

        @Override
        public SchemaParser<String, String> schemaParser() {
            return null;
        }

        @Override
        protected String readData(ParsedSchema<String> schema, ByteBuffer buffer, int start, int length) {
            return new String(buffer.array(), start, length, StandardCharsets.UTF_8);
        }
    }

    private final class StubResolver implements SchemaResolver<String, String> {
        @Override
        public SchemaLookupResult<String> resolveSchemaByArtifactReference(ArtifactReference ref) {
            lookups.incrementAndGet();
            if (lookupFailure != null) {
                throw lookupFailure;
            }
            if (failFirstLookup) {
                failFirstLookup = false;
                throw new IllegalStateException("no schema for " + ref.getGlobalId());
            }
            return SchemaLookupResult.<String>builder().parsedSchema(new ParsedSchemaImpl<String>())
                    .globalId(42L).groupId("default").artifactId("OrderEvent").version("1").build();
        }

        @Override
        public SchemaLookupResult<String> resolveSchema(Record<String> data) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setClientFacade(RegistryClientFacade clientFacade) {
        }

        @Override
        public void setArtifactResolverStrategy(ArtifactReferenceResolverStrategy<String, String> strategy) {
        }

        @Override
        public SchemaParser<String, String> getSchemaParser() {
            return null;
        }

        @Override
        public void reset() {
        }

        @Override
        public void close() {
        }
    }
}
