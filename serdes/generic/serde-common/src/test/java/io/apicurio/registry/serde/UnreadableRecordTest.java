package io.apicurio.registry.serde;

import com.microsoft.kiota.ApiException;
import com.microsoft.kiota.ApiExceptionBuilder;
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

import java.io.EOFException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Proxy;
import java.net.ConnectException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unreadable records fail by default and are skipped with {@code apicurio.registry.deserializer.on-error=skip}.
 */
class UnreadableRecordTest {

    private static final String TOPIC = "orders";
    private static final long KNOWN_GLOBAL_ID = 42;
    private static final long DELETED_GLOBAL_ID = 99;
    private static final long NOT_FOUND_GLOBAL_ID = 404;
    private static final long UNAVAILABLE_GLOBAL_ID = 503;
    private static final long UNREACHABLE_GLOBAL_ID = 7;
    private static final long INTERRUPTED_GLOBAL_ID = 8;
    private static final long BODY_READ_FAILED_GLOBAL_ID = 9;
    private static final Map<String, Object> ORDER = Map.of("orderId", "ORD-1");

    /** Global IDs looked up, in order. */
    private final List<Long> schemaLookups = new ArrayList<>();
    private ContractRuleSet ruleset;

    private RegistryClientFacade facade() {
        return (RegistryClientFacade) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{RegistryClientFacade.class}, (proxy, method, args) -> {
                    String name = method.getName();
                    if (name.equals("getSchemaByGlobalId") || name.equals("getSchemaBytesByGlobalId")) {
                        long globalId = (Long) args[0];
                        schemaLookups.add(globalId);
                        if (globalId == NOT_FOUND_GLOBAL_ID || globalId == UNAVAILABLE_GLOBAL_ID) {
                            throw httpError((int) globalId);
                        }
                        if (globalId == UNREACHABLE_GLOBAL_ID) {
                            throw new UncheckedIOException(new ConnectException("Connection refused"));
                        }
                        if (globalId == INTERRUPTED_GLOBAL_ID) {
                            // What the registry client throws when its retry backoff is interrupted
                            throw new RuntimeException("Retry interrupted", new InterruptedException());
                        }
                        if (globalId == BODY_READ_FAILED_GLOBAL_ID) {
                            throw new UncheckedIOException(new EOFException("Premature end of response body"));
                        }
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

    private static ApiException httpError(int status) {
        return new ApiExceptionBuilder().withMessage("HTTP " + status).withResponseStatusCode(status).build();
    }

    /** Reads {@link #ORDER}; fails on data byte 0x7F (corrupt) or 0x7E (truncated, I/O error). */
    private static class MapDeserializer extends AbstractDeserializer<String, Map<String, Object>> {

        MapDeserializer(RegistryClientFacade facade) {
            super(facade, new DefaultSchemaResolver<>());
        }

        @Override
        protected Map<String, Object> readData(ParsedSchema<String> schema, ByteBuffer buffer, int start,
                int length) {
            if (length > 0 && buffer.array()[start] == 0x7F) {
                throw new IllegalArgumentException("Malformed data: length is negative");
            }
            if (length > 0 && buffer.array()[start] == 0x7E) {
                throw new UncheckedIOException(new IOException("Unexpected end of input"));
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

    /**
     * Recovers from every failure the way the Protobuf fallback does: returns {@link #RECOVERED}, or fails
     * with the original failure suppressed when the data byte is 0x7E or 0x7F (unparseable without a schema).
     */
    private static final class RecoveringMapDeserializer extends MapDeserializer {

        static final Map<String, Object> RECOVERED = Map.of("orderId", "recovered");

        RecoveringMapDeserializer(RegistryClientFacade facade) {
            super(facade);
        }

        @Override
        protected Map<String, Object> recoverDeserialization(String topic, byte[] data, RuntimeException failure) {
            byte dataByte = data[data.length - 1];
            if (dataByte == 0x7E || dataByte == 0x7F) {
                IllegalStateException recoveryFailure = new IllegalStateException("Fallback parsing failed");
                recoveryFailure.addSuppressed(failure);
                throw recoveryFailure;
            }
            return RECOVERED;
        }
    }

    private MapDeserializer deserializer(Map<String, Object> extraConfig) {
        return configure(new MapDeserializer(facade()), extraConfig);
    }

    private <D extends MapDeserializer> D configure(D deserializer, Map<String, Object> extraConfig) {
        Map<String, Object> config = new HashMap<>();
        config.put(SerdeConfig.REGISTRY_URL, "http://localhost:1/apis/registry/v3");
        config.put(SerdeConfig.USE_ID, "globalId");
        config.putAll(extraConfig);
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

        // Failures are not cached
        assertNull(deserializer.deserializeData(TOPIC, payload(DELETED_GLOBAL_ID, (byte) 1)));
        assertSame(ORDER, deserializer.deserializeData(TOPIC, payload(KNOWN_GLOBAL_ID, (byte) 1)));
        assertEquals(1, schemaLookups.stream().filter(id -> id == KNOWN_GLOBAL_ID).count());
        assertEquals(2, schemaLookups.stream().filter(id -> id == DELETED_GLOBAL_ID).count());
    }

    @Test
    void testRecordWithoutSchemaReferenceIsSkipped() {
        // Headers-mode record read without headers: no magic byte, no reference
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
    void testSchemaNotFoundInTheRegistryIsSkipped() {
        assertNull(skipping().deserializeData(TOPIC, payload(NOT_FOUND_GLOBAL_ID, (byte) 1)));
    }

    @Test
    void testTransientRegistryFailureIsNotSkipped() {
        MapDeserializer deserializer = skipping();

        RuntimeException unavailable = assertThrows(RuntimeException.class,
                () -> deserializer.deserializeData(TOPIC, payload(UNAVAILABLE_GLOBAL_ID, (byte) 1)));
        assertEquals("HTTP 503", rootCause(unavailable).getMessage());

        RuntimeException unreachable = assertThrows(RuntimeException.class,
                () -> deserializer.readData(TOPIC, new byte[] {1},
                        ArtifactReference.builder().globalId(UNREACHABLE_GLOBAL_ID).build()));
        assertEquals("Connection refused", rootCause(unreachable).getMessage());

        assertSame(ORDER, deserializer.deserializeData(TOPIC, payload(KNOWN_GLOBAL_ID, (byte) 1)));
    }

    @Test
    void testPayloadThatFailsToDecodeWithAnIoErrorIsSkipped() {
        // Decode-time I/O errors recur, so they are skipped
        assertNull(skipping().deserializeData(TOPIC, payload(KNOWN_GLOBAL_ID, (byte) 0x7E)));
    }

    @Test
    void testTransientFailuresAreRecognizedInCausesAndSuppressedExceptions() {
        RuntimeException wrapped = new RuntimeException("lookup failed", httpError(401));
        assertTrue(AbstractDeserializer.isTransientRegistryFailure(wrapped, false));

        RuntimeException fallbackFailed = new IllegalArgumentException("cannot parse");
        fallbackFailed.addSuppressed(httpError(503));
        assertTrue(AbstractDeserializer.isTransientRegistryFailure(fallbackFailed, false));

        assertTrue(AbstractDeserializer.isTransientRegistryFailure(new ApiException("no status"), false));
        assertFalse(AbstractDeserializer.isTransientRegistryFailure(
                new RuntimeException("lookup failed", httpError(404)), false));
        assertFalse(AbstractDeserializer.isTransientRegistryFailure(
                new UncheckedIOException(new IOException("Unexpected end of input")), false));
        assertTrue(AbstractDeserializer.isTransientRegistryFailure(
                new UncheckedIOException(new IOException("Unexpected end of input")), true));
        assertTrue(AbstractDeserializer.isTransientRegistryFailure(
                new RuntimeException("Retry interrupted", new InterruptedException()), false));
        assertTrue(AbstractDeserializer.isTransientRegistryFailure(
                new RuntimeException("lookup failed", new CancellationException()), false));
    }

    @Test
    void testFailureReportedByACallerIsSkippedUnlessTransient() {
        MapDeserializer deserializer = skipping();
        assertNull(deserializer.handleUnreadableRecord(TOPIC, new IllegalStateException("Headers cannot be null")));

        ApiException unavailable = httpError(503);
        assertSame(unavailable, assertThrows(ApiException.class,
                () -> deserializer.handleUnreadableRecord(TOPIC, unavailable)));

        IllegalStateException failure = new IllegalStateException("Headers cannot be null");
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> deserializer(Map.of()).handleUnreadableRecord(TOPIC, failure)));
    }

    @Test
    void testInterruptedRegistryRetryIsNotSkipped() {
        MapDeserializer deserializer = skipping();

        RuntimeException e = assertThrows(RuntimeException.class,
                () -> deserializer.deserializeData(TOPIC, payload(INTERRUPTED_GLOBAL_ID, (byte) 1)));
        assertTrue(rootCause(e) instanceof InterruptedException, "root cause: " + rootCause(e));
        assertFalse(Thread.currentThread().isInterrupted());
    }

    @Test
    void testPermanentFailureIsNotSkippedWhileTheThreadIsInterrupted() {
        MapDeserializer deserializer = skipping();

        RuntimeException e;
        boolean stillInterrupted;
        Thread.currentThread().interrupt();
        try {
            e = assertThrows(RuntimeException.class,
                    () -> deserializer.deserializeData(TOPIC, payload(NOT_FOUND_GLOBAL_ID, (byte) 1)));
        } finally {
            // Clears the flag, so that it cannot leak into other tests
            stillInterrupted = Thread.interrupted();
        }
        assertEquals("HTTP 404", rootCause(e).getMessage());
        assertTrue(stillInterrupted, "the interrupt flag must be left set");
        assertNull(deserializer.deserializeData(TOPIC, payload(NOT_FOUND_GLOBAL_ID, (byte) 1)));
    }

    @Test
    void testRecoveredRecordIsReturned() {
        MapDeserializer deserializer = configure(new RecoveringMapDeserializer(facade()), Map.of());

        assertSame(RecoveringMapDeserializer.RECOVERED,
                deserializer.deserializeData(TOPIC, payload(UNAVAILABLE_GLOBAL_ID, (byte) 1)));
    }

    @Test
    void testFailedRecoveryAfterALookupIoFailureIsNotSkipped() {
        MapDeserializer deserializer = configure(new RecoveringMapDeserializer(facade()),
                Map.of(SerdeConfig.DESERIALIZER_ON_ERROR, "skip"));

        // An I/O failure while reading the registry response may not recur, even though it is no socket error
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> deserializer.deserializeData(TOPIC, payload(BODY_READ_FAILED_GLOBAL_ID, (byte) 0x7E)));
        assertEquals("Fallback parsing failed", e.getMessage());
        assertEquals("Premature end of response body", rootCause(e.getSuppressed()[0]).getMessage());
    }

    @Test
    void testFailedRecoveryAfterAPermanentFailureIsSkipped() {
        MapDeserializer deserializer = configure(new RecoveringMapDeserializer(facade()),
                Map.of(SerdeConfig.DESERIALIZER_ON_ERROR, "skip"));

        // Decode-time I/O error, then a failed recovery: both recur
        assertNull(deserializer.deserializeData(TOPIC, payload(KNOWN_GLOBAL_ID, (byte) 0x7E)));
        // Schema not found, then a failed recovery
        assertNull(deserializer.deserializeData(TOPIC, payload(NOT_FOUND_GLOBAL_ID, (byte) 0x7F)));
    }

    @Test
    void testFailedRecoveryFailsTheReadByDefault() {
        MapDeserializer deserializer = configure(new RecoveringMapDeserializer(facade()), Map.of());

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> deserializer.deserializeData(TOPIC, payload(KNOWN_GLOBAL_ID, (byte) 0x7E)));
        assertEquals("Fallback parsing failed", e.getMessage());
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
