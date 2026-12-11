package io.apicurio.registry.util;

import io.apicurio.registry.content.ContentHandle;
import io.apicurio.registry.content.extract.ContentNameResolver;
import io.apicurio.registry.content.extract.UnresolvableContentNameException;
import io.apicurio.registry.storage.error.InvalidArtifactIdException;
import io.apicurio.registry.types.provider.ArtifactTypeUtilProvider;

/**
 * Applies {@link ArtifactTypeUtilProvider#getContentNameResolver()}: for artifact types whose content declares
 * their identity (for example an Agent Skill's {@code name}), the artifact ID must equal that name. Content whose
 * name cannot be resolved is rejected rather than stored under an ID that was not derived from it. Types without
 * a resolver are never affected.
 */
public final class ArtifactIdBinding {

    private ArtifactIdBinding() {
    }

    /**
     * Resolves the artifact ID of a new artifact.
     *
     * @param provider the provider of the artifact's type
     * @param requestedId the artifact ID in the request, possibly {@code null} or blank
     * @param content the content of the first version, possibly {@code null} (no first version)
     * @return the name declared in the content when the type binds the artifact ID to it and no ID was
     *         requested; otherwise {@code requestedId}
     * @throws InvalidArtifactIdException if the type binds the artifact ID to the content name and the name
     *         cannot be resolved or differs from the requested ID
     */
    public static String resolve(ArtifactTypeUtilProvider provider, String requestedId, ContentHandle content) {
        String name = boundName(provider, content);
        if (name == null) {
            return requestedId;
        }
        if (requestedId == null || requestedId.trim().isEmpty()) {
            return name;
        }
        requireMatch(requestedId, name);
        return requestedId;
    }

    /**
     * Checks that the content of a new or updated version declares the name the artifact is bound to.
     *
     * @throws InvalidArtifactIdException if the type binds the artifact ID to the content name and the name
     *         cannot be resolved or differs from the artifact ID
     */
    public static void verify(ArtifactTypeUtilProvider provider, String artifactId, ContentHandle content) {
        String name = boundName(provider, content);
        if (name != null) {
            requireMatch(artifactId, name);
        }
    }

    private static String boundName(ArtifactTypeUtilProvider provider, ContentHandle content) {
        ContentNameResolver resolver = provider == null ? null : provider.getContentNameResolver();
        if (resolver == null || content == null) {
            return null;
        }
        try {
            return resolver.resolveName(content);
        } catch (UnresolvableContentNameException e) {
            throw new InvalidArtifactIdException("The artifact ID of this type is the name declared in the content,"
                    + " which cannot be determined: " + e.getMessage());
        }
    }

    private static void requireMatch(String artifactId, String name) {
        if (!name.equals(artifactId)) {
            throw new InvalidArtifactIdException("The artifact ID '" + artifactId
                    + "' must match the name declared in the content ('" + name + "') for artifacts of"
                    + " this type. Omit the artifact ID to use the declared name.");
        }
    }
}
