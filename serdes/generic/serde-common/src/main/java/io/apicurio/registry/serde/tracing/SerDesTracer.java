/*
 * Copyright 2024 Red Hat
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.apicurio.registry.serde.tracing;

import io.apicurio.registry.resolver.SchemaLookupResult;

import java.util.logging.Logger;

/**
 * Traces serialize and deserialize operations. No OpenTelemetry type appears in the signatures: the
 * serdes declare opentelemetry-api optional, so this interface and its implementations must load and
 * run with that jar absent (issue #11566). {@link #create()} picks the OpenTelemetry implementation
 * only when the API is on the classpath.
 */
public interface SerDesTracer {

    static SerDesTracer create() {
        try {
            // The class is initialized here, inside the guard, so a GlobalOpenTelemetry whose
            // static initializer fails also falls back to the no-op tracer.
            Class.forName("io.opentelemetry.api.GlobalOpenTelemetry", true,
                    SerDesTracer.class.getClassLoader());
            return new OpenTelemetrySerDesTracer();
        } catch (ClassNotFoundException absent) {
            return new NoOpSerDesTracer();
        } catch (LinkageError broken) {
            // A logger field in an interface would be implicitly public API, so it is fetched
            // here instead; getLogger caches, and each create() call logs once.
            Logger.getLogger(SerDesTracer.class.getName()).warning(
                    "opentelemetry-api is on the classpath but cannot be linked ("
                            + broken.getClass().getSimpleName() + ": " + broken.getMessage()
                            + "); the serdes run without tracing.");
            return new NoOpSerDesTracer();
        }
    }

    <T> T traceSerialize(String topic, SerDesOperation<T> operation);

    <T> T traceDeserialize(String topic, SerDesOperation<T> operation);

    <T> T traceSchemaResolve(String topic, String operationType, SerDesOperation<T> operation);

    /**
     * Decorates the span of a traced operation with the identifiers of the schema it used.
     */
    static void setSchemaAttributes(SerDesSpan span, SchemaLookupResult<?> schema, boolean cacheHit) {
        if (schema == null || !span.isRecording()) {
            return;
        }
        span.setAttribute(SerDesAttributes.CACHE_HIT, cacheHit);
        if (schema.getGroupId() != null) {
            span.setAttribute(SerDesAttributes.GROUP_ID, schema.getGroupId());
        }
        if (schema.getArtifactId() != null) {
            span.setAttribute(SerDesAttributes.ARTIFACT_ID, schema.getArtifactId());
        }
        if (schema.getVersion() != null) {
            span.setAttribute(SerDesAttributes.VERSION, schema.getVersion());
        }
    }

    @FunctionalInterface
    interface SerDesOperation<T> {
        T execute(SerDesSpan span);
    }
}
