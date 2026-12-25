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
import io.apicurio.registry.serde.config.SerdeConfig;


import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Runs inside a classloader that hides opentelemetry-api; see {@link SerDesOtelAbsentTest}. Must not
 * import any io.opentelemetry type, or loading it there fails for the wrong reason.
 */
public class TracingSmoke {

    /**
     * A real record through the deserializer entry point: the header-based readData path, with
     * a stub resolver, exactly as DeserializerTracingTest drives it with OpenTelemetry present.
     */
    public static String deserialize(byte[] data) {
        StringDeserializer deserializer = new StringDeserializer(new StubResolver());
        return deserializer.readData("orders", data, ArtifactReference.builder().globalId(42L).build());
    }

    /**
     * The other deserializer entry point, deserializeData, the path KafkaDeserializer uses for
     * payloads without headers. The wire form is the magic byte, a 4-byte id (any value; the
     * stub resolver ignores it), then the payload.
     */
    public static String deserializeData(byte[] data) {
        StringDeserializer deserializer = new StringDeserializer(new StubResolver());
        // The constructor resolver wins, so the SCHEMA_RESOLVER entry is not consulted. The TCCL
        // switch in the test matters for the name-resolved defaults this path triggers (the id
        // handler and the fallback provider); only the parser is a direct instantiation.
        deserializer.configure(new SerdeConfig(new HashMap<>()), false);
        return deserializer.deserializeData("orders", data);
    }

    public static int serialize() {
        SerDesTracer tracer = SerDesTracer.create();
        return tracer.traceSerialize("orders", span -> {
            span.setAttribute(SerDesAttributes.DATA_SIZE, 5L);
            SerDesTracer.setSchemaAttributes(span, null, false);
            return 7;
        });
    }


    static final class StringDeserializer extends AbstractDeserializer<String, String> {

        StringDeserializer(SchemaResolver<String, String> resolver) {
            super(resolver);
        }

        @Override
        public SchemaParser<String, String> schemaParser() {
            return new SchemaParser<String, String>() {
                @Override
                public String artifactType() {
                    return "TEST";
                }

                @Override
                public String parseSchema(byte[] rawSchema,
                        Map<String, ParsedSchema<String>> resolvedReferences) {
                    return new String(rawSchema, StandardCharsets.UTF_8);
                }

                @Override
                public ParsedSchema<String> getSchemaFromData(Record<String> data) {
                    return new ParsedSchemaImpl<>();
                }

                @Override
                public ParsedSchema<String> getSchemaFromData(Record<String> data, boolean dereference) {
                    return new ParsedSchemaImpl<>();
                }
            };
        }

        @Override
        protected String readData(ParsedSchema<String> schema,
                ByteBuffer buffer, int start, int length) {
            return new String(buffer.array(), start, length, StandardCharsets.UTF_8);
        }
    }

    static final class StubResolver implements SchemaResolver<String, String> {

        @Override
        public SchemaLookupResult<String> resolveSchemaByArtifactReference(
                ArtifactReference ref) {
            return SchemaLookupResult.<String>builder()
                    .parsedSchema(new ParsedSchemaImpl<String>())
                    .globalId(42L).groupId("default").artifactId("OrderEvent").version("1").build();
        }

        @Override
        public SchemaLookupResult<String> resolveSchema(
                Record<String> data) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setClientFacade(RegistryClientFacade clientFacade) {
        }

        @Override
        public void setArtifactResolverStrategy(
                ArtifactReferenceResolverStrategy<String, String> strategy) {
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
