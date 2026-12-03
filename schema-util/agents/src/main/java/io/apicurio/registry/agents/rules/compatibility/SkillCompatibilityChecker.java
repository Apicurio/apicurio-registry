package io.apicurio.registry.agents.rules.compatibility;

import io.apicurio.registry.agents.content.util.SkillDocument;
import io.apicurio.registry.content.TypedContent;
import io.apicurio.registry.rules.compatibility.AbstractCompatibilityChecker;
import io.apicurio.registry.rules.compatibility.SimpleCompatibilityDifference;
import io.apicurio.registry.rules.violation.UnprocessableSchemaException;

import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Compatibility checker for versions of one Agent Skill.
 * <p>
 * {@code allowed-tools} is the set of tools an agent may run without asking, so it is treated as a permission
 * set. Tokens are compared as exact strings ({@code Bash(git:*)} and {@code Bash(git:status)} differ).
 * <ul>
 * <li>{@code BACKWARD}: a new version must keep every tool of the previous one, so clients and policies that
 * rely on the skill being able to use a tool keep working. Adding a tool (a permission expansion) is
 * allowed.</li>
 * <li>{@code FORWARD}: the previous version must keep every tool of the new one, so the new version must not
 * need a tool that an approval of the previous version did not grant. Adding a tool is rejected, removing
 * one is allowed.</li>
 * <li>{@code FULL}: both, so the set of tools must not change.</li>
 * </ul>
 * Changing {@code name} is rejected at every level. Changes to the description, body, {@code license},
 * {@code compatibility} and {@code metadata} are compatible.
 */
public class SkillCompatibilityChecker extends AbstractCompatibilityChecker<SimpleCompatibilityDifference> {

    @Override
    protected Set<SimpleCompatibilityDifference> isBackwardsCompatibleWith(String existing, String proposed,
            Map<String, TypedContent> resolvedReferences) {
        SkillDocument before = parse(existing);
        SkillDocument after = parse(proposed);
        Set<SimpleCompatibilityDifference> differences = new LinkedHashSet<>();

        String beforeName = before.getText(SkillDocument.NAME);
        String afterName = after.getText(SkillDocument.NAME);
        if (!Objects.equals(beforeName, afterName)) {
            // Order the names so that FULL, which checks both directions, reports one difference.
            String first = String.valueOf(beforeName);
            String second = String.valueOf(afterName);
            if (first.compareTo(second) > 0) {
                first = String.valueOf(afterName);
                second = String.valueOf(beforeName);
            }
            differences.add(new SimpleCompatibilityDifference("The skill name differs between versions ('" + first
                    + "' and '" + second + "'); a skill is identified by its name.", "/" + SkillDocument.NAME));
        }

        Set<String> afterTools = new HashSet<>(Arrays.asList(after.getAllowedTools()));
        for (String tool : new LinkedHashSet<>(Arrays.asList(before.getAllowedTools()))) {
            if (!afterTools.contains(tool)) {
                differences.add(new SimpleCompatibilityDifference("Tool '" + tool
                        + "' is in 'allowed-tools' of one version but not the other. Removing a pre-approved tool"
                        + " breaks BACKWARD compatibility; adding one expands the skill's permissions and breaks"
                        + " FORWARD compatibility.", "/" + SkillDocument.ALLOWED_TOOLS));
            }
        }
        return differences;
    }

    private static SkillDocument parse(String content) {
        try {
            return SkillDocument.parse(content);
        } catch (SkillDocument.SkillParseException e) {
            throw new UnprocessableSchemaException("Agent Skill compatibility requires a parsable SKILL.md: "
                    + e.getMessage(), e);
        }
    }
}
