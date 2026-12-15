package io.apicurio.registry.agents.content.extract;

import com.fasterxml.jackson.databind.JsonNode;
import io.apicurio.registry.agents.content.util.SkillDocument;
import io.apicurio.registry.content.ContentHandle;
import io.apicurio.registry.content.extract.StructuredContentExtractor;
import io.apicurio.registry.content.extract.StructuredElement;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Extracts structured elements from an Agent Skill for search indexing: one {@code tool} element per
 * {@code allowed-tools} token, one {@code metadata-key} element per {@code metadata} key, and a
 * {@code license} element.
 */
public class SkillStructuredContentExtractor implements StructuredContentExtractor {

    private static final Logger log = LoggerFactory.getLogger(SkillStructuredContentExtractor.class);

    @Override
    public List<StructuredElement> extract(ContentHandle content) {
        try {
            SkillDocument skill = SkillDocument.parse(content.content());
            if (!skill.getAnchorFields().isEmpty()) {
                // The parsed values of anchored or aliased fields are not the ones written.
                return Collections.emptyList();
            }
            List<StructuredElement> elements = new ArrayList<>();
            for (String tool : skill.getAllowedTools()) {
                elements.add(new StructuredElement("tool", tool));
            }
            JsonNode metadata = skill.getFields().get(SkillDocument.METADATA);
            if (metadata != null && metadata.isObject()) {
                metadata.fieldNames().forEachRemaining(key -> elements.add(new StructuredElement("metadata-key", key)));
            }
            String license = skill.getText(SkillDocument.LICENSE);
            if (license != null && !license.isBlank()) {
                elements.add(new StructuredElement("license", license));
            }
            return elements;
        } catch (SkillDocument.SkillParseException e) {
            log.debug("Failed to extract structured content from Agent Skill: {}", e.getMessage());
            return Collections.emptyList();
        }
    }
}
