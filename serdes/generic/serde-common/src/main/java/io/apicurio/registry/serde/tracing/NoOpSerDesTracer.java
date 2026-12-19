package io.apicurio.registry.serde.tracing;

/**
 * The {@link SerDesTracer} used when opentelemetry-api is not on the classpath. The operations run
 * unchanged; their spans simply record nothing.
 */
final class NoOpSerDesTracer implements SerDesTracer {

    private static final SerDesSpan NOT_RECORDING = new SerDesSpan() {
        @Override
        public boolean isRecording() {
            return false;
        }

        @Override
        public void setAttribute(String key, long value) {
        }

        @Override
        public void setAttribute(String key, String value) {
        }

        @Override
        public void setAttribute(String key, boolean value) {
        }
    };

    @Override
    public <T> T traceSerialize(String topic, SerDesOperation<T> operation) {
        return operation.execute(NOT_RECORDING);
    }

    @Override
    public <T> T traceDeserialize(String topic, SerDesOperation<T> operation) {
        return operation.execute(NOT_RECORDING);
    }

    @Override
    public <T> T traceSchemaResolve(String topic, String operationType, SerDesOperation<T> operation) {
        return operation.execute(NOT_RECORDING);
    }
}
