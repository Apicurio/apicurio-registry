package io.apicurio.registry.serde.tracing;

/**
 * A span handed to serde tracing operations, without any OpenTelemetry type in the signature. Issue
 * #11566: the serdes declare opentelemetry-api optional, so every class loaded on the always-taken
 * serialize and deserialize paths must reference this boundary instead of
 * {@code io.opentelemetry.api.trace.Span}.
 */
public interface SerDesSpan {

    boolean isRecording();

    // Plain string keys trade compile-time type safety for a classpath without opentelemetry-api;
    // implementers must route each value through the overload that matches its type.
    void setAttribute(String key, long value);

    void setAttribute(String key, String value);

    void setAttribute(String key, boolean value);
}
