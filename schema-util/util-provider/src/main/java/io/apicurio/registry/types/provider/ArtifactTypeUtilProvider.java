package io.apicurio.registry.types.provider;

import io.apicurio.registry.content.ContentAccepter;
import io.apicurio.registry.content.canon.ContentCanonicalizer;
import io.apicurio.registry.content.dereference.ContentDereferencer;
import io.apicurio.registry.content.extract.ContentExtractor;
import io.apicurio.registry.content.extract.ContentNameResolver;
import io.apicurio.registry.content.extract.NoopStructuredContentExtractor;
import io.apicurio.registry.content.extract.StructuredContentExtractor;
import io.apicurio.registry.content.refs.ReferenceArtifactIdentifierExtractor;
import io.apicurio.registry.content.refs.ReferenceFinder;
import io.apicurio.registry.rules.compatibility.CompatibilityChecker;
import io.apicurio.registry.rules.validity.ContentValidator;

import java.util.Set;

/**
 * Interface providing different utils per artifact type * compatibility checker * content canonicalizer *
 * content validator * rules * etc ...
 */
public interface ArtifactTypeUtilProvider {

    String getArtifactType();

    Set<String> getContentTypes();

    ContentAccepter getContentAccepter();

    ContentCanonicalizer getContentCanonicalizer();

    ContentExtractor getContentExtractor();

    ContentValidator getContentValidator();

    CompatibilityChecker getCompatibilityChecker();

    ContentDereferencer getContentDereferencer();

    ReferenceFinder getReferenceFinder();

    boolean supportsReferencesWithContext();

    ReferenceArtifactIdentifierExtractor getReferenceArtifactIdentifierExtractor();

    /**
     * Returns the structured content extractor for this artifact type. The extractor identifies
     * searchable structured elements within the artifact content (e.g., schema names, paths,
     * fields). Returns a no-op extractor by default; override in providers that support
     * structured extraction.
     *
     * @return a structured content extractor for this artifact type
     */
    default StructuredContentExtractor getStructuredContentExtractor() {
        return NoopStructuredContentExtractor.INSTANCE;
    }

    /**
     * Returns the file extensions that unambiguously identify this artifact type
     * (e.g., {@code .avsc} for Avro, {@code .proto} for Protobuf). Extensions must
     * include the leading dot and be lowercase. Ambiguous extensions like {@code .json}
     * or {@code .yaml} should not be listed — those fall back to content-based detection.
     *
     * @return the unambiguous file extensions for this artifact type
     */
    default Set<String> getFileExtensions() {
        return Set.of();
    }

    /**
     * Returns the resolver of the name that content of this type declares as its identity, for types whose
     * artifact ID is bound to that name; {@code null} for most types. When present, the registry uses the
     * resolved name as the artifact ID when a create request omits one, and rejects a create, a new version, a
     * draft update or a draft publication whose content declares a different name, or whose name cannot be
     * resolved.
     *
     * @return the content name resolver, or {@code null} if the artifact ID is not bound to the content
     */
    default ContentNameResolver getContentNameResolver() {
        return null;
    }

    /**
     * Indicates whether the artifact ID of this type is bound to the name declared in the content.
     *
     * @return whether {@link #getContentNameResolver()} is present
     */
    default boolean isArtifactIdBoundToContentName() {
        return getContentNameResolver() != null;
    }
}
