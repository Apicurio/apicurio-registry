package io.apicurio.registry.agents.content.util;

import io.apicurio.registry.agents.content.util.SkillDocument.SkillParseException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkillDocumentTest {

    @Test
    void testParsesFrontmatterAndKeepsBody() throws SkillParseException {
        SkillDocument skill = SkillDocument.parse("---\nname: pdf-processing\ndescription: Handle PDFs.\n---\n# PDF\n");
        assertEquals("pdf-processing", skill.getText(SkillDocument.NAME));
        assertEquals("Handle PDFs.", skill.getText(SkillDocument.DESCRIPTION));
        assertEquals("name: pdf-processing\ndescription: Handle PDFs.\n", skill.getFrontmatter());
        assertEquals("# PDF\n", skill.getBody());
    }

    /**
     * The frontmatter ends at the first closing '---' line: a horizontal rule in the body and a YAML document
     * marker inside a fenced block belong to the body.
     */
    @Test
    void testDelimiterLinesInBodyStayInBody() throws SkillParseException {
        String body = "# Steps\n\nIntro\n\n---\n\nExample config:\n\n```yaml\n---\nname: not-the-skill\n"
                + "allowed-tools: Bash\n---\n```\n";
        SkillDocument skill = SkillDocument.parse("---\nname: real-skill\ndescription: Real.\nallowed-tools: Read\n---\n"
                + body);
        assertEquals("real-skill", skill.getText(SkillDocument.NAME));
        assertArrayEquals(new String[] {"Read"}, skill.getAllowedTools());
        assertEquals(body, skill.getBody());
    }

    @Test
    void testBomAndCrlfAreAccepted() throws SkillParseException {
        SkillDocument skill = SkillDocument.parse("\uFEFF---\r\nname: my-skill\r\ndescription: A skill\r\n---\r\nBody\r\n");
        assertEquals("my-skill", skill.getText(SkillDocument.NAME));
        assertEquals("A skill", skill.getText(SkillDocument.DESCRIPTION));
        assertEquals("Body\r\n", skill.getBody());
    }

    @Test
    void testClosingDelimiterAtEndOfFileWithoutNewline() throws SkillParseException {
        SkillDocument skill = SkillDocument.parse("---\nname: my-skill\ndescription: A skill\n---");
        assertEquals("my-skill", skill.getText(SkillDocument.NAME));
        assertEquals("", skill.getBody());
    }

    @Test
    void testDelimiterWithTrailingTextDoesNotCloseFrontmatter() {
        SkillParseException e = assertThrows(SkillParseException.class,
                () -> SkillDocument.parse("---\nname: my-skill\ndescription: A skill\n--- not a delimiter\n"));
        assertTrue(e.getMessage().contains("not closed"), e.getMessage());
    }

    // Parser cases ported from skills-ref tests/test_parser.py (Apache-2.0, agentskills/agentskills 83021e2).

    @Test
    void testMissingFrontmatter() {
        SkillParseException e = assertThrows(SkillParseException.class,
                () -> SkillDocument.parse("# No frontmatter here"));
        assertTrue(e.getMessage().contains("must start with"), e.getMessage());
    }

    @Test
    void testUnclosedFrontmatter() {
        SkillParseException e = assertThrows(SkillParseException.class,
                () -> SkillDocument.parse("---\nname: my-skill\ndescription: A test skill\n"));
        assertTrue(e.getMessage().contains("not closed"), e.getMessage());
    }

    @Test
    void testInvalidYaml() {
        SkillParseException e = assertThrows(SkillParseException.class,
                () -> SkillDocument.parse("---\nname: [invalid\ndescription: broken\n---\nBody here\n"));
        assertTrue(e.getMessage().startsWith("Invalid YAML"), e.getMessage());
    }

    @Test
    void testNonMappingFrontmatter() {
        SkillParseException e = assertThrows(SkillParseException.class,
                () -> SkillDocument.parse("---\n- just\n- a\n- list\n---\nBody\n"));
        assertEquals("SKILL.md frontmatter must be a YAML mapping.", e.getMessage());
    }

    @Test
    void testEmptyFrontmatterIsNotAMapping() {
        SkillParseException e = assertThrows(SkillParseException.class, () -> SkillDocument.parse("---\n---\nBody\n"));
        assertEquals("SKILL.md frontmatter must be a YAML mapping.", e.getMessage());
    }

    @Test
    void testDuplicateKeysAreRejected() {
        SkillParseException e = assertThrows(SkillParseException.class,
                () -> SkillDocument.parse("---\nname: a\nname: b\ndescription: d\n---\n"));
        assertTrue(e.getMessage().startsWith("Invalid YAML"), e.getMessage());
    }

    @Test
    void testAliasesAreNotExpanded() throws SkillParseException {
        // A "billion laughs" style document must not be expanded into a huge tree.
        StringBuilder yaml = new StringBuilder("---\nname: my-skill\ndescription: d\nmetadata:\n  a: &a x\n");
        for (int i = 0; i < 20; i++) {
            yaml.append("  b").append(i).append(": *a\n");
        }
        yaml.append("---\n");
        SkillDocument skill = SkillDocument.parse(yaml.toString());
        assertEquals(21, skill.getFields().get(SkillDocument.METADATA).size());
        // The YAML parser reports an alias as the anchor name rather than copying the anchored value.
        assertEquals("a", skill.getFields().get(SkillDocument.METADATA).get("b0").asText());
    }

    @Test
    void testAllowedToolsAreSplitOnWhitespace() throws SkillParseException {
        SkillDocument skill = SkillDocument.parse(
                "---\nname: s\ndescription: d\nallowed-tools: \"  Bash(git:*)   Bash(jq:*)\tRead \"\n---\n");
        assertArrayEquals(new String[] {"Bash(git:*)", "Bash(jq:*)", "Read"}, skill.getAllowedTools());
    }
}
