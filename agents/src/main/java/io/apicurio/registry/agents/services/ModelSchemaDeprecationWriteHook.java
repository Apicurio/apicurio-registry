package io.apicurio.registry.agents.services;

import io.apicurio.registry.content.TypedContent;
import io.apicurio.registry.extensions.ArtifactVersionWriteHook;
import io.apicurio.registry.extensions.VersionWriteContext;
import io.apicurio.registry.storage.dto.ContentWrapperDto;
import io.apicurio.registry.types.ArtifactType;
import jakarta.enterprise.context.ApplicationScoped;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Emits a one-time deprecation warning when a {@code MODEL_SCHEMA} artifact or version is written.
 * Existing artifacts remain readable, searchable, and valid through the 3.x line; removal is scheduled
 * for 4.0.
 */
@ApplicationScoped
public class ModelSchemaDeprecationWriteHook implements ArtifactVersionWriteHook {

    private static final Logger log = LoggerFactory.getLogger(ModelSchemaDeprecationWriteHook.class);

    static final String DEPRECATION_MESSAGE = "Artifact type MODEL_SCHEMA is deprecated since 3.5.0 and "
            + "scheduled for removal in 4.0. Use JSON Schema (JSON) for LLM structured outputs, or "
            + "configure a custom artifact type instead.";

    private final AtomicBoolean warned = new AtomicBoolean(false);

    @Override
    @SuppressWarnings("deprecation")
    public ContentWrapperDto prepareContent(VersionWriteContext context, TypedContent content) {
        if (context != null && ArtifactType.MODEL_SCHEMA.equals(context.getArtifactType())
                && warned.compareAndSet(false, true)) {
            log.warn(DEPRECATION_MESSAGE);
        }
        return null;
    }

    boolean hasWarned() {
        return warned.get();
    }

    void resetForTesting() {
        warned.set(false);
    }
}
