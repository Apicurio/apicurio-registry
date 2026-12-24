package io.apicurio.registry.agents.content.canon;

import io.apicurio.registry.agents.content.util.SkillDocument;
import io.apicurio.registry.content.ContentHandle;
import io.apicurio.registry.content.TypedContent;
import io.apicurio.registry.types.ContentTypes;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class SkillContentCanonicalizerTest {

    private final SkillContentCanonicalizer canonicalizer = new SkillContentCanonicalizer();

    private String canonicalize(String content) {
        TypedContent result = canonicalizer.canonicalize(
                TypedContent.create(ContentHandle.create(content), ContentTypes.TEXT_MARKDOWN), Map.of());
        assertEquals(ContentTypes.TEXT_MARKDOWN, result.getContentType());
        return result.getContent().content();
    }

    @Test
    void testKeysAreEmittedInFixedOrder() {
        String content = "---\nzeta: z\nallowed-tools: \"Read   Bash(git:*)\"\nmetadata:\n  version: \"1.0\"\n"
                + "  author: me\ncompatibility: Needs git\nalpha: a\nlicense: MIT\ndescription: Does things.\n"
                + "name: my-skill\n---\n# Body\n";
        assertEquals("---\n"
                + "name: \"my-skill\"\n"
                + "description: \"Does things.\"\n"
                + "license: \"MIT\"\n"
                + "compatibility: \"Needs git\"\n"
                + "metadata:\n"
                + "  author: \"me\"\n"
                + "  version: \"1.0\"\n"
                + "allowed-tools: \"Read Bash(git:*)\"\n"
                + "alpha: \"a\"\n"
                + "zeta: \"z\"\n"
                + "---\n"
                + "# Body\n", canonicalize(content));
    }

    @Test
    void testCrlfAndBomFrontmatterIsEquivalentToLf() {
        String lf = "---\nname: my-skill\ndescription: Does things.\n---\nBody\n";
        String crlfBom = "\uFEFF---\r\ndescription: Does things.\r\nname: my-skill\r\n---\r\nBody\n";
        assertEquals(canonicalize(lf), canonicalize(crlfBom));
    }

    @Test
    void testBodyIsKeptByteForByte() {
        String body = "# Title\r\n\r\n---\r\n\n```yaml\n---\nname: other\n---\n```\n  trailing spaces  \n\n";
        String canonical = canonicalize("---\r\nname: my-skill\r\ndescription: d\r\n---\r\n" + body);
        assertEquals("---\nname: \"my-skill\"\ndescription: \"d\"\n---\n" + body, canonical);
    }

    @Test
    void testCanonicalFormIsStableAndKeepsValues() throws Exception {
        String content = "---\nname: my-skill\ndescription: \"Line one\\nline two: with colon\"\n"
                + "metadata:\n  version: \"1.0\"\n  flag: \"true\"\n---\nBody\n";
        String once = canonicalize(content);
        assertEquals(once, canonicalize(once));
        SkillDocument original = SkillDocument.parse(content);
        SkillDocument canonical = SkillDocument.parse(once);
        assertEquals(original.getFields(), canonical.getFields());
    }

    @Test
    void testUnparsableContentIsReturnedUnchanged() {
        TypedContent content = TypedContent.create(ContentHandle.create("# Not a skill\n"), ContentTypes.TEXT_MARKDOWN);
        assertSame(content, canonicalizer.canonicalize(content, Map.of()));
    }
}
