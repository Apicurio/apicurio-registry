package io.apicurio.registry.util;

import io.apicurio.registry.content.ContentHandle;
import io.apicurio.registry.content.extract.ExtractedMetaData;
import io.apicurio.registry.storage.error.InvalidArtifactIdException;
import io.apicurio.registry.types.provider.ArtifactTypeUtilProvider;

/**
 * Applies {@link ArtifactTypeUtilProvider#isArtifactIdBoundToContentName()}: for artifact types whose content
 * declares their identity (for example an Agent Skill's {@code name}), the artifact ID must equal that name.
 * Types that do not opt in are never affected.
 */
public final class ArtifactIdBinding {

    private ArtifactIdBinding() {
    }

    /**
     * Resolves the artifact ID of a new artifact.
     *
     * @param provider the provider of the artifact's type
     * @param requestedId the artifact ID in the request, possibly {@code null} or blank
     * @param content the content of the first version, possibly {@code null}
     * @return the name declared in the content when the type binds the artifact ID to it and no ID was
     *         requested; otherwise {@code requestedId}
     * @throws InvalidArtifactIdException if the requested ID differs from the name declared in the content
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
     * Checks that the content of a new version declares the name the artifact is bound to.
     *
     * @throws InvalidArtifactIdException if the type binds the artifact ID to the content name and they differ
     */
    public static void verify(ArtifactTypeUtilProvider provider, String artifactId, ContentHandle content) {
        String name = boundName(provider, content);
        if (name != null) {
            requireMatch(artifactId, name);
        }
    }

    private static String boundName(ArtifactTypeUtilProvider provider, ContentHandle content) {
        if (provider == null || content == null || !provider.isArtifactIdBoundToContentName()) {
            return null;
        }
        ExtractedMetaData metaData = provider.getContentExtractor().extract(content);
        if (metaData == null || metaData.getName() == null || metaData.getName().isEmpty()) {
            return null;
        }
        return metaData.getName();
    }

    private static void requireMatch(String artifactId, String name) {
        if (!name.equals(artifactId)) {
            throw new InvalidArtifactIdException("The artifact ID '" + artifactId
                    + "' must match the name declared in the content ('" + name + "') for artifacts of"
                    + " this type. Omit the artifact ID to use the declared name.");
        }
    }
}
