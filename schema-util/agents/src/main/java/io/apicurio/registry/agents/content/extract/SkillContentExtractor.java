package io.apicurio.registry.agents.content.extract;

import io.apicurio.registry.agents.content.util.SkillDocument;
import io.apicurio.registry.content.ContentHandle;
import io.apicurio.registry.content.extract.ContentExtractor;
import io.apicurio.registry.content.extract.ExtractedMetaData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Extracts the artifact name and description of an Agent Skill from the {@code name} and {@code description}
 * fields of its {@code SKILL.md} frontmatter.
 */
public class SkillContentExtractor implements ContentExtractor {

    private static final Logger log = LoggerFactory.getLogger(SkillContentExtractor.class);

    @Override
    public ExtractedMetaData extract(ContentHandle content) {
        try {
            SkillDocument skill = SkillDocument.parse(content.content());
            if (!skill.getAnchorFields().isEmpty()) {
                // The parsed values of anchored or aliased fields are not the ones written.
                return null;
            }
            String name = skill.getText(SkillDocument.NAME);
            String description = skill.getText(SkillDocument.DESCRIPTION);
            if (name == null && description == null) {
                return null;
            }
            ExtractedMetaData metaData = new ExtractedMetaData();
            metaData.setName(name);
            metaData.setDescription(description);
            return metaData;
        } catch (SkillDocument.SkillParseException e) {
            log.debug("Error extracting metadata from Agent Skill content: {}", e.getMessage());
            return null;
        }
    }
}
