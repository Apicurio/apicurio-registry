package io.apicurio.registry.agents.rules.validity;

import com.fasterxml.jackson.databind.JsonNode;
import io.apicurio.registry.agents.content.util.SkillDocument;
import io.apicurio.registry.content.TypedContent;
import io.apicurio.registry.rest.v3.beans.ArtifactReference;
import io.apicurio.registry.rules.validity.ContentValidator;
import io.apicurio.registry.rules.validity.ValidityLevel;
import io.apicurio.registry.rules.violation.RuleViolation;
import io.apicurio.registry.rules.violation.RuleViolationException;
import io.apicurio.registry.types.RuleType;

import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Content validator for Agent Skill ({@code SKILL.md}) artifacts, following the frontmatter rules of the Agent
 * Skills specification (https://agentskills.io/specification).
 * <p>
 * {@code SYNTAX_ONLY} checks that the frontmatter is present, is a YAML mapping and uses no YAML anchors or
 * aliases. {@code FULL} also checks
 * every field; each broken rule is reported as its own violation, whose context is the JSON Pointer of the
 * field ({@code /name}, {@code /metadata/<key>}, ...). As in the {@code skills-ref} reference validator,
 * frontmatter fields that the specification does not define are rejected. The body is not validated.
 */
public class SkillContentValidator implements ContentValidator {

    static final int MAX_NAME_LENGTH = 64;
    static final int MAX_DESCRIPTION_LENGTH = 1024;
    static final int MAX_COMPATIBILITY_LENGTH = 500;

    private static final Set<String> KNOWN_FIELDS = Set.of(SkillDocument.NAME, SkillDocument.DESCRIPTION,
            SkillDocument.LICENSE, SkillDocument.COMPATIBILITY, SkillDocument.METADATA, SkillDocument.ALLOWED_TOOLS);
    private static final Pattern NAME_CHARACTERS = Pattern.compile("[a-z0-9-]+");

    @Override
    public void validate(ValidityLevel level, TypedContent content, Map<String, TypedContent> resolvedReferences)
            throws RuleViolationException {
        if (level == ValidityLevel.NONE) {
            return;
        }
        SkillDocument skill;
        try {
            skill = SkillDocument.parse(content.getContent().content());
        } catch (SkillDocument.SkillParseException e) {
            throw new RuleViolationException("Invalid Agent Skill", RuleType.VALIDITY, level.name(),
                    Set.of(new RuleViolation(e.getMessage(), "")));
        }
        // Anchors and aliases are a syntax problem: the parsed values would not be the ones written.
        if (!skill.getAnchorFields().isEmpty()) {
            Set<RuleViolation> anchors = new LinkedHashSet<>();
            for (String field : skill.getAnchorFields()) {
                anchors.add(new RuleViolation("YAML anchors and aliases are not allowed in SKILL.md frontmatter.",
                        "/" + escape(field)));
            }
            throw new RuleViolationException("Invalid Agent Skill", RuleType.VALIDITY, level.name(), anchors);
        }
        if (level == ValidityLevel.SYNTAX_ONLY) {
            return;
        }

        Set<RuleViolation> violations = new LinkedHashSet<>();
        JsonNode fields = skill.getFields();
        validateName(fields.get(SkillDocument.NAME), violations);
        validateDescription(fields.get(SkillDocument.DESCRIPTION), violations);
        validateOptionalString(fields, SkillDocument.LICENSE, violations);
        if (validateOptionalString(fields, SkillDocument.COMPATIBILITY, violations)) {
            int length = codePoints(fields.get(SkillDocument.COMPATIBILITY).asText());
            if (length < 1 || length > MAX_COMPATIBILITY_LENGTH) {
                violations.add(new RuleViolation("Field 'compatibility' must be 1-" + MAX_COMPATIBILITY_LENGTH
                        + " characters long (it has " + length + ").", "/" + SkillDocument.COMPATIBILITY));
            }
        }
        validateMetadata(fields.get(SkillDocument.METADATA), violations);
        if (fields.has(SkillDocument.ALLOWED_TOOLS) && !fields.get(SkillDocument.ALLOWED_TOOLS).isTextual()) {
            violations.add(new RuleViolation(
                    "Field 'allowed-tools' must be a space-separated string of tool names, not a list or other value.",
                    "/" + SkillDocument.ALLOWED_TOOLS));
        }
        for (Iterator<String> names = fields.fieldNames(); names.hasNext();) {
            String field = names.next();
            if (!KNOWN_FIELDS.contains(field)) {
                violations.add(new RuleViolation("Unexpected frontmatter field '" + field
                        + "'. Put additional properties under 'metadata'.", "/" + escape(field)));
            }
        }

        if (!violations.isEmpty()) {
            throw new RuleViolationException("Invalid Agent Skill", RuleType.VALIDITY, level.name(), violations);
        }
    }

    private static void validateName(JsonNode name, Set<RuleViolation> violations) {
        String path = "/" + SkillDocument.NAME;
        if (name == null) {
            violations.add(new RuleViolation("Missing required field 'name'.", path));
            return;
        }
        if (!name.isTextual()) {
            violations.add(new RuleViolation("Field 'name' must be a string.", path));
            return;
        }
        String value = name.asText();
        int length = codePoints(value);
        if (length < 1 || length > MAX_NAME_LENGTH) {
            violations.add(new RuleViolation("Field 'name' must be 1-" + MAX_NAME_LENGTH
                    + " characters long (it has " + length + ").", path));
        }
        if (!value.isEmpty() && !NAME_CHARACTERS.matcher(value).matches()) {
            violations.add(new RuleViolation(
                    "Field 'name' may only contain lowercase letters (a-z), digits (0-9) and hyphens.", path));
        }
        if (value.startsWith("-") || value.endsWith("-")) {
            violations.add(new RuleViolation("Field 'name' must not start or end with a hyphen.", path));
        }
        if (value.contains("--")) {
            violations.add(new RuleViolation("Field 'name' must not contain consecutive hyphens.", path));
        }
    }

    private static void validateDescription(JsonNode description, Set<RuleViolation> violations) {
        String path = "/" + SkillDocument.DESCRIPTION;
        if (description == null) {
            violations.add(new RuleViolation("Missing required field 'description'.", path));
            return;
        }
        if (!description.isTextual() || description.asText().isBlank()) {
            violations.add(new RuleViolation("Field 'description' must be a non-empty string.", path));
            return;
        }
        int length = codePoints(description.asText());
        if (length > MAX_DESCRIPTION_LENGTH) {
            violations.add(new RuleViolation("Field 'description' must be at most " + MAX_DESCRIPTION_LENGTH
                    + " characters long (it has " + length + ").", path));
        }
    }

    /**
     * Reports a violation if the field is present and not a string.
     *
     * @return whether the field is present and a string
     */
    private static boolean validateOptionalString(JsonNode fields, String field, Set<RuleViolation> violations) {
        JsonNode value = fields.get(field);
        if (value == null) {
            return false;
        }
        if (!value.isTextual()) {
            violations.add(new RuleViolation("Field '" + field + "' must be a string.", "/" + field));
            return false;
        }
        return true;
    }

    private static void validateMetadata(JsonNode metadata, Set<RuleViolation> violations) {
        String path = "/" + SkillDocument.METADATA;
        if (metadata == null) {
            return;
        }
        if (!metadata.isObject()) {
            violations.add(new RuleViolation("Field 'metadata' must be a map from string keys to string values.",
                    path));
            return;
        }
        metadata.fields().forEachRemaining(entry -> {
            if (!entry.getValue().isTextual()) {
                violations.add(new RuleViolation("Value of metadata key '" + entry.getKey()
                        + "' must be a string; quote it in YAML (for example \"1.0\").",
                        path + "/" + escape(entry.getKey())));
            }
        });
    }

    private static int codePoints(String value) {
        return value.codePointCount(0, value.length());
    }

    private static String escape(String segment) {
        return segment.replace("~", "~0").replace("/", "~1");
    }

    @Override
    public void validateReferences(TypedContent content, List<ArtifactReference> references)
            throws RuleViolationException {
        // Agent Skills do not support references yet.
    }
}
