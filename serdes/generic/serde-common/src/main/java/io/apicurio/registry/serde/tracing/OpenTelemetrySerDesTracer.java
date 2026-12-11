package io.apicurio.registry.serde.tracing;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.TracerProvider;
import io.opentelemetry.context.Scope;

/**
 * The {@link SerDesTracer} used when opentelemetry-api is on the classpath. Only
 * {@link SerDesTracer#create()} instantiates this class, after confirming the API is loadable, so a
 * missing jar never reaches the references below.
 */
final class OpenTelemetrySerDesTracer implements SerDesTracer {

    private static final String INSTRUMENTATION_NAME = "io.apicurio.registry.serde";
    private static final String INSTRUMENTATION_VERSION = "3.x";
    private static final SerDesSpan INVALID = new OtSpan(Span.getInvalid());

    private boolean isTracingEnabled() {
        return GlobalOpenTelemetry.getTracerProvider() != TracerProvider.noop();
    }

    @Override
    public <T> T traceSerialize(String topic, SerDesOperation<T> operation) {
        return trace("serde.serialize", topic, "serialize", operation);
    }

    @Override
    public <T> T traceDeserialize(String topic, SerDesOperation<T> operation) {
        return trace("serde.deserialize", topic, "deserialize", operation);
    }

    @Override
    public <T> T traceSchemaResolve(String topic, String operationType,
            SerDesOperation<T> operation) {
        return trace("serde.resolve_schema", topic, operationType, operation);
    }

    private <T> T trace(String spanName, String topic, String operationType,
            SerDesOperation<T> operation) {
        if (!isTracingEnabled()) {
            return operation.execute(INVALID);
        }
        Tracer tracer = GlobalOpenTelemetry.getTracer(INSTRUMENTATION_NAME, INSTRUMENTATION_VERSION);
        Span span = tracer.spanBuilder(spanName)
                .setSpanKind(SpanKind.INTERNAL)
                .setAttribute(SerDesAttributes.TOPIC, topic)
                .setAttribute(SerDesAttributes.OPERATION, operationType)
                .startSpan();

        try (Scope scope = span.makeCurrent()) {
            T result = operation.execute(new OtSpan(span));
            span.setStatus(StatusCode.OK);
            return result;
        } catch (Exception e) {
            span.setStatus(StatusCode.ERROR, e.getMessage());
            span.recordException(e);
            if (e instanceof RuntimeException re) {
                throw re;
            }
            throw new RuntimeException(e);
        } finally {
            span.end();
        }
    }

    private static final class OtSpan implements SerDesSpan {

        private final Span span;

        OtSpan(Span span) {
            this.span = span;
        }

        @Override
        public boolean isRecording() {
            return span.isRecording();
        }

        @Override
        public void setAttribute(String key, long value) {
            span.setAttribute(key, value);
        }

        @Override
        public void setAttribute(String key, String value) {
            span.setAttribute(key, value);
        }

        @Override
        public void setAttribute(String key, boolean value) {
            span.setAttribute(key, value);
        }
    }
}
