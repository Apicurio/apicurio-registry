package io.apicurio.registry.agents.content.extract;

import io.apicurio.registry.content.ContentHandle;
import io.apicurio.registry.content.extract.ExtractedMetaData;
import io.apicurio.registry.content.extract.StructuredElement;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class SkillContentExtractorTest {

    private static final String SKILL = "---\nname: pdf-processing\ndescription: Extract PDF text.\nlicense: Apache-2.0\n"
            + "metadata:\n  author: example-org\n  version: \"1.0\"\nallowed-tools: Bash(git:*) Bash(jq:*) Read\n---\n"
            + "# Body\n\n---\n\n```yaml\n---\nname: decoy\nallowed-tools: Write\n---\n```\n";

    @Test
    void testNameAndDescriptionComeFromFrontmatter() {
        ExtractedMetaData metaData = new SkillContentExtractor().extract(ContentHandle.create(SKILL));
        assertEquals("pdf-processing", metaData.getName());
        assertEquals("Extract PDF text.", metaData.getDescription());
    }

    @Test
    void testUnparsableContentHasNoMetadata() {
        assertNull(new SkillContentExtractor().extract(ContentHandle.create("# Just Markdown")));
    }

    @Test
    void testStructuredElements() {
        List<StructuredElement> elements = new SkillStructuredContentExtractor().extract(ContentHandle.create(SKILL));
        assertEquals(List.of(
                new StructuredElement("tool", "Bash(git:*)"),
                new StructuredElement("tool", "Bash(jq:*)"),
                new StructuredElement("tool", "Read"),
                new StructuredElement("metadata-key", "author"),
                new StructuredElement("metadata-key", "version"),
                new StructuredElement("license", "Apache-2.0")), elements);
    }

    @Test
    void testStructuredElementsOfMinimalAndUnparsableSkills() {
        SkillStructuredContentExtractor extractor = new SkillStructuredContentExtractor();
        assertEquals(List.of(), extractor.extract(ContentHandle.create("---\nname: s\ndescription: d\n---\n")));
        assertEquals(List.of(), extractor.extract(ContentHandle.create("# Just Markdown")));
        // allowed-tools given as a list is invalid; no tool elements are made up from it.
        assertEquals(List.of(), extractor.extract(ContentHandle.create(
                "---\nname: s\ndescription: d\nallowed-tools: [Read]\n---\n")));
    }
}
