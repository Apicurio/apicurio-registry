package io.apicurio.registry.agents.content.canon;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator;
import io.apicurio.registry.agents.content.util.SkillDocument;
import io.apicurio.registry.content.ContentHandle;
import io.apicurio.registry.content.TypedContent;
import io.apicurio.registry.content.canon.ContentCanonicalizer;
import io.apicurio.registry.types.ContentTypes;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Canonicalizer for Agent Skill ({@code SKILL.md}) content.
 * <p>
 * The frontmatter is re-emitted with LF line endings, every string double-quoted, and keys in a fixed order:
 * {@code name}, {@code description}, {@code license}, {@code compatibility}, {@code metadata} (with its keys
 * sorted), {@code allowed-tools} (tokens separated by a single space), then any other keys sorted. A leading
 * byte order mark is dropped. The body is kept byte for byte, including its line endings: it is free-form
 * Markdown, whose meaning the registry does not interpret. Content that cannot be parsed is returned as is.
 */
public class SkillContentCanonicalizer implements ContentCanonicalizer {

    private static final List<String> FIELD_ORDER = List.of(SkillDocument.NAME, SkillDocument.DESCRIPTION,
            SkillDocument.LICENSE, SkillDocument.COMPATIBILITY, SkillDocument.METADATA, SkillDocument.ALLOWED_TOOLS);

    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory()
            .disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER)
            .disable(YAMLGenerator.Feature.SPLIT_LINES));

    @Override
    public TypedContent canonicalize(TypedContent content, Map<String, TypedContent> resolvedReferences) {
        try {
            SkillDocument skill = SkillDocument.parse(content.getContent().content());
            String frontmatter = YAML.writeValueAsString(order(skill.getFields())).replace("\r\n", "\n");
            String canonical = "---\n" + frontmatter + "---\n" + skill.getBody();
            return TypedContent.create(ContentHandle.create(canonical), ContentTypes.TEXT_MARKDOWN);
        } catch (Exception e) {
            return content;
        }
    }

    private static ObjectNode order(ObjectNode fields) {
        ObjectNode ordered = JsonNodeFactory.instance.objectNode();
        for (String field : FIELD_ORDER) {
            JsonNode value = fields.get(field);
            if (value == null) {
                continue;
            }
            if (field.equals(SkillDocument.METADATA) && value.isObject()) {
                value = sorted((ObjectNode) value);
            } else if (field.equals(SkillDocument.ALLOWED_TOOLS) && value.isTextual()) {
                value = TextNode.valueOf(String.join(" ", value.asText().trim().split("\\s+")));
            }
            ordered.set(field, value);
        }
        List<String> others = new ArrayList<>();
        fields.fieldNames().forEachRemaining(name -> {
            if (!FIELD_ORDER.contains(name)) {
                others.add(name);
            }
        });
        others.stream().sorted().forEach(name -> ordered.set(name, fields.get(name)));
        return ordered;
    }

    private static ObjectNode sorted(ObjectNode object) {
        ObjectNode result = JsonNodeFactory.instance.objectNode();
        List<String> keys = new ArrayList<>();
        object.fieldNames().forEachRemaining(keys::add);
        keys.stream().sorted().forEach(key -> result.set(key, object.get(key)));
        return result;
    }
}
