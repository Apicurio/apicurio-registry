package io.apicurio.registry.util;

import io.apicurio.registry.content.ContentHandle;
import io.apicurio.registry.storage.error.InvalidArtifactIdException;
import io.apicurio.registry.types.ArtifactType;
import io.apicurio.registry.types.provider.ArtifactTypeUtilProvider;
import io.apicurio.registry.types.provider.DefaultArtifactTypeUtilProviderImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    @ParameterizedTest
    @ValueSource(strings = {"# not a skill", "---\nname: [broken\n---\n", "---\ndescription: no name\n---\n",
        "---\nname: 42\ndescription: d\n---\n"})
    void testContentWithoutResolvableNameIsRejected(String text) {
        ContentHandle content = ContentHandle.create(text);
        InvalidArtifactIdException e = assertThrows(InvalidArtifactIdException.class,
                () -> ArtifactIdBinding.resolve(provider(ArtifactType.SKILL), null, content));
        assertTrue(e.getMessage().startsWith("The artifact ID of this type is the name declared in the content,"
                + " which cannot be determined: "), e.getMessage());
        assertThrows(InvalidArtifactIdException.class,
                () -> ArtifactIdBinding.resolve(provider(ArtifactType.SKILL), "any", content));
        assertThrows(InvalidArtifactIdException.class,
                () -> ArtifactIdBinding.verify(provider(ArtifactType.SKILL), "any", content));
    }

    @Test
    void testAnchorsAreRejectedWithoutDerivingAnId() {
        ContentHandle anchored = ContentHandle.create("---\nname: &n my-skill\ndescription: *n\n---\n");
        InvalidArtifactIdException e = assertThrows(InvalidArtifactIdException.class,
                () -> ArtifactIdBinding.resolve(provider(ArtifactType.SKILL), null, anchored));
        assertEquals("The artifact ID of this type is the name declared in the content, which cannot be"
                + " determined: YAML anchors and aliases are not allowed in SKILL.md frontmatter.", e.getMessage());
    }

    @Test
    void testNoContentIsNotBound() {
        assertEquals("any", ArtifactIdBinding.resolve(provider(ArtifactType.SKILL), "any", null));
        assertNull(ArtifactIdBinding.resolve(provider(ArtifactType.SKILL), null, null));
    }

    @Test
    void testOtherTypesAreUnaffected() {
        // An MCP tool declares a name too, but its type does not bind the artifact ID to it.
        ContentHandle tool = ContentHandle.create(
                "{\"name\": \"some-tool\", \"description\": \"d\", \"inputSchema\": {\"type\": \"object\"}}");
        assertEquals("other", ArtifactIdBinding.resolve(provider(ArtifactType.MCP_TOOL), "other", tool));
        assertNull(ArtifactIdBinding.resolve(provider(ArtifactType.MCP_TOOL), null, tool));
        assertDoesNotThrow(() -> ArtifactIdBinding.verify(provider(ArtifactType.MCP_TOOL), "other", tool));
        // Unparsable content of a type without a resolver is left to its rules.
        ContentHandle garbage = ContentHandle.create("not json");
        assertEquals("other", ArtifactIdBinding.resolve(provider(ArtifactType.MCP_TOOL), "other", garbage));
        assertNull(ArtifactIdBinding.resolve(provider(ArtifactType.MCP_TOOL), null, garbage));
    }
}
