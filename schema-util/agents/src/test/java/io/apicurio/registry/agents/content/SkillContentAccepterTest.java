package io.apicurio.registry.agents.content;

import io.apicurio.registry.content.ContentHandle;
import io.apicurio.registry.content.TypedContent;
import io.apicurio.registry.types.ArtifactType;
import io.apicurio.registry.types.ContentTypes;
import io.apicurio.registry.types.provider.ArtifactTypeUtilProvider;
import io.apicurio.registry.types.provider.DefaultArtifactTypeUtilProviderImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkillContentAccepterTest {

    private static final String SKILL = "---\nname: my-skill\ndescription: A skill\n---\n# Instructions\n";

    private final SkillContentAccepter accepter = new SkillContentAccepter();
    private final DefaultArtifactTypeUtilProviderImpl factory = new DefaultArtifactTypeUtilProviderImpl(true);

    private boolean accepts(String content, String contentType) {
        return accepter.acceptsContent(TypedContent.create(ContentHandle.create(content), contentType), Map.of());
    }

    /** Mirrors ArtifactTypeUtil.discoverType in the app module: the first accepting provider wins. */
    private String detect(String content, String contentType) {
        TypedContent typed = TypedContent.create(ContentHandle.create(content), contentType);
        return factory.getAllArtifactTypeProviders().stream()
                .filter(p -> p.getContentAccepter().acceptsContent(typed, Map.of()))
                .map(ArtifactTypeUtilProvider::getArtifactType).findFirst().orElse(null);
    }

    @Test
    void testAcceptsSkill() {
        assertTrue(accepts(SKILL, ContentTypes.TEXT_MARKDOWN));
        assertTrue(accepts(SKILL, "text/markdown; charset=utf-8"));
        assertTrue(accepts(SKILL, null));
        // Invalid field values are for the validity rule to report, not a reason to stop detecting the type.
        assertTrue(accepts("---\nname: Bad--Name\ndescription: 3\n---\n", ContentTypes.TEXT_MARKDOWN));
        // Anchors and aliases too: the skill is detected, and the validity rule rejects it with a violation.
        assertTrue(accepts("---\nname: &n my-skill\ndescription: *n\n---\n", ContentTypes.TEXT_MARKDOWN));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "# Just a README\n\nSome text.\n",
        "---\ntitle: A blog post\nlayout: post\n---\nHello\n",
        "---\nname: only-a-name\n---\nHello\n",
        "---\ndescription: only a description\n---\n",
        "---\nname: unclosed\ndescription: d\n",
        "---\n- a\n- list\n---\n"
    })
    void testDoesNotClaimOtherMarkdown(String content) {
        assertFalse(accepts(content, ContentTypes.TEXT_MARKDOWN));
        assertEquals(null, detect(content, ContentTypes.TEXT_MARKDOWN));
    }

    @Test
    void testDoesNotClaimNonMarkdownContentTypes() {
        // A multi-document YAML file can look like frontmatter.
        assertFalse(accepts(SKILL, ContentTypes.APPLICATION_YAML));
        assertFalse(accepts(SKILL, ContentTypes.APPLICATION_JSON));
    }

    @Test
    void testSkillIsDetectedAsSkill() {
        assertEquals(ArtifactType.SKILL, detect(SKILL, ContentTypes.TEXT_MARKDOWN));
        // A body that looks like other formats does not change the detected type.
        String tricky = "---\nname: my-skill\ndescription: d\n---\n```graphql\ntype Query {\n  a: String\n}\n```\n"
                + "```proto\nsyntax = \"proto3\";\nmessage A {}\n```\n";
        assertEquals(ArtifactType.SKILL, detect(tricky, ContentTypes.TEXT_MARKDOWN));
    }

    static Stream<Arguments> otherTypes() {
        return Stream.of(
                Arguments.of(ArtifactType.OPENAPI, "openapi: 3.0.0\ninfo:\n  title: t\n  version: '1'\npaths: {}\n",
                        ContentTypes.APPLICATION_YAML),
                Arguments.of(ArtifactType.ASYNCAPI, "asyncapi: 2.0.0\ninfo:\n  title: t\n  version: '1'\nchannels: {}\n",
                        ContentTypes.APPLICATION_YAML),
                Arguments.of(ArtifactType.PROMPT_TEMPLATE,
                        "---\ntemplateId: t\ntemplate: Hello {{name}}\nname: my-skill\ndescription: d\n",
                        ContentTypes.APPLICATION_YAML),
                Arguments.of(ArtifactType.MCP_TOOL,
                        "{\"name\": \"t\", \"description\": \"d\", \"inputSchema\": {\"type\": \"object\"}}",
                        ContentTypes.APPLICATION_JSON));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("otherTypes")
    void testOtherTypesAreUnaffected(String type, String content, String contentType) {
        assertFalse(accepts(content, contentType));
        assertEquals(type, detect(content, contentType));
    }
}
