package io.apicurio.registry.util;

import io.apicurio.registry.content.ContentHandle;
import io.apicurio.registry.storage.error.InvalidArtifactIdException;
import io.apicurio.registry.types.ArtifactType;
import io.apicurio.registry.types.provider.ArtifactTypeUtilProvider;
import io.apicurio.registry.types.provider.DefaultArtifactTypeUtilProviderImpl;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ArtifactIdBindingTest {

    private static final ContentHandle SKILL = ContentHandle.create("---\nname: my-skill\ndescription: d\n---\n");

    private final DefaultArtifactTypeUtilProviderImpl factory = new DefaultArtifactTypeUtilProviderImpl(true);

    private ArtifactTypeUtilProvider provider(String type) {
        return factory.getArtifactTypeProvider(type);
    }

    @Test
    void testMissingIdIsTakenFromContentName() {
        assertEquals("my-skill", ArtifactIdBinding.resolve(provider(ArtifactType.SKILL), null, SKILL));
        assertEquals("my-skill", ArtifactIdBinding.resolve(provider(ArtifactType.SKILL), " ", SKILL));
    }

    @Test
    void testMatchingIdIsKept() {
        assertEquals("my-skill", ArtifactIdBinding.resolve(provider(ArtifactType.SKILL), "my-skill", SKILL));
        assertDoesNotThrow(() -> ArtifactIdBinding.verify(provider(ArtifactType.SKILL), "my-skill", SKILL));
    }

    @Test
    void testMismatchingIdIsRejected() {
        InvalidArtifactIdException e = assertThrows(InvalidArtifactIdException.class,
                () -> ArtifactIdBinding.resolve(provider(ArtifactType.SKILL), "other", SKILL));
        assertEquals("The artifact ID 'other' must match the name declared in the content ('my-skill') for"
                + " artifacts of this type. Omit the artifact ID to use the declared name.", e.getMessage());
        assertThrows(InvalidArtifactIdException.class,
                () -> ArtifactIdBinding.verify(provider(ArtifactType.SKILL), "other", SKILL));
    }

    @Test
    void testContentWithoutNameIsNotBound() {
        ContentHandle unparsable = ContentHandle.create("# not a skill");
        assertNull(ArtifactIdBinding.resolve(provider(ArtifactType.SKILL), null, unparsable));
        assertEquals("any", ArtifactIdBinding.resolve(provider(ArtifactType.SKILL), "any", unparsable));
        assertEquals("any", ArtifactIdBinding.resolve(provider(ArtifactType.SKILL), "any", null));
    }

    @Test
    void testOtherTypesAreUnaffected() {
        // An MCP tool declares a name too, but its type does not bind the artifact ID to it.
        ContentHandle tool = ContentHandle.create(
                "{\"name\": \"some-tool\", \"description\": \"d\", \"inputSchema\": {\"type\": \"object\"}}");
        assertEquals("other", ArtifactIdBinding.resolve(provider(ArtifactType.MCP_TOOL), "other", tool));
        assertNull(ArtifactIdBinding.resolve(provider(ArtifactType.MCP_TOOL), null, tool));
        assertDoesNotThrow(() -> ArtifactIdBinding.verify(provider(ArtifactType.MCP_TOOL), "other", tool));
    }
}
