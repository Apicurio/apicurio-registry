package io.apicurio.registry.agents.content.extract;

import io.apicurio.registry.agents.content.util.SkillDocument;
import io.apicurio.registry.content.ContentHandle;
import io.apicurio.registry.content.extract.ContentNameResolver;
import io.apicurio.registry.content.extract.UnresolvableContentNameException;

/**
 * Resolves the {@code name} of an Agent Skill, to which its artifact ID is bound. Content that cannot be parsed,
 * uses YAML anchors or aliases (whose parsed values would be wrong), or declares no {@code name} string has no
 * name that can be trusted.
 */
public class SkillNameResolver implements ContentNameResolver {

    @Override
    public String resolveName(ContentHandle content) {
        SkillDocument skill;
        try {
            skill = SkillDocument.parse(content.content());
        } catch (SkillDocument.SkillParseException e) {
            throw new UnresolvableContentNameException(e.getMessage());
        }
        if (!skill.getAnchorFields().isEmpty()) {
            throw new UnresolvableContentNameException(SkillDocument.ANCHORS_NOT_ALLOWED);
        }
        String name = skill.getText(SkillDocument.NAME);
        if (name == null || name.isEmpty()) {
            throw new UnresolvableContentNameException("SKILL.md frontmatter must declare 'name' as a non-empty string.");
        }
        return name;
    }
}
