package io.apicurio.registry.agents.content;

import io.apicurio.registry.agents.content.util.SkillDocument;
import io.apicurio.registry.content.ContentAccepter;
import io.apicurio.registry.content.TypedContent;

import java.util.Locale;
import java.util.Map;

/**
 * Content accepter for Agent Skill ({@code SKILL.md}) artifacts.
 * <p>
 * Accepts Markdown whose YAML frontmatter parses and declares both {@code name} and {@code description}, so
 * ordinary Markdown, or Markdown with unrelated frontmatter, is not claimed. Content declared with a
 * non-Markdown content type (for example a multi-document YAML file) is never claimed.
 */
public class SkillContentAccepter implements ContentAccepter {

    @Override
    public boolean acceptsContent(TypedContent content, Map<String, TypedContent> resolvedReferences) {
        String contentType = content.getContentType();
        if (contentType != null && !contentType.toLowerCase(Locale.ROOT).contains("markdown")) {
            return false;
        }
        try {
            SkillDocument skill = SkillDocument.parse(content.getContent().content());
            return skill.getFields().has(SkillDocument.NAME) && skill.getFields().has(SkillDocument.DESCRIPTION);
        } catch (SkillDocument.SkillParseException | RuntimeException e) {
            return false;
        }
    }
}
