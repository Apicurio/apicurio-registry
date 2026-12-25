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

/**
 * Span attribute keys as plain strings: the tracing boundary must load without opentelemetry-api
 * (issue #11566). The OpenTelemetry span has setAttribute overloads for these value types, so the
 * keys produce the same attributes the typed keys did.
 */
public final class SerDesAttributes {

    public static final String TOPIC = "messaging.destination.name";
    public static final String OPERATION = "apicurio.registry.serde.operation";
    public static final String DATA_SIZE = "apicurio.registry.serde.data_size";
    public static final String CACHE_HIT = "apicurio.registry.serde.cache_hit";

    public static final String GROUP_ID = "apicurio.registry.group_id";
    public static final String ARTIFACT_ID = "apicurio.registry.artifact_id";
    public static final String VERSION = "apicurio.registry.version";

    private SerDesAttributes() {
    }
}
