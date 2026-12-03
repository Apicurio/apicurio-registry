package io.apicurio.registry.agents.content.util;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.yaml.snakeyaml.LoaderOptions;

import java.io.IOException;

/**
 * A parsed Agent Skill {@code SKILL.md} file (https://agentskills.io/specification): YAML frontmatter followed
 * by a Markdown body.
 * <p>
 * The file must start with a line that is exactly {@code ---}, optionally preceded by a UTF-8 byte order mark.
 * The frontmatter ends at the first later line that is exactly {@code ---}; everything after that line is the
 * body, kept as written. Lines may end with LF or CRLF. A {@code ---} line in the body, such as a Markdown
 * horizontal rule or a YAML document marker in a fenced block, is therefore part of the body.
 * <p>
 * The frontmatter is parsed into a JSON tree only: YAML tags never instantiate Java types, aliases are not
 * expanded, duplicate keys are rejected and the size and nesting depth are bounded.
 */
public final class SkillDocument {

    public static final String NAME = "name";
    public static final String DESCRIPTION = "description";
    public static final String LICENSE = "license";
    public static final String COMPATIBILITY = "compatibility";
    public static final String METADATA = "metadata";
    public static final String ALLOWED_TOOLS = "allowed-tools";

    private static final String DELIMITER = "---";
    private static final char BOM = '\uFEFF';
    private static final int MAX_FRONTMATTER_CODE_POINTS = 64 * 1024;
    private static final int MAX_NESTING_DEPTH = 10;
    private static final int MAX_ALIASES = 10;

    private static final ObjectMapper YAML = createYamlMapper();

    private final String frontmatter;
    private final ObjectNode fields;
    private final String body;

    private SkillDocument(String frontmatter, ObjectNode fields, String body) {
        this.frontmatter = frontmatter;
        this.fields = fields;
        this.body = body;
    }

    private static ObjectMapper createYamlMapper() {
        LoaderOptions options = new LoaderOptions();
        options.setCodePointLimit(MAX_FRONTMATTER_CODE_POINTS);
        options.setNestingDepthLimit(MAX_NESTING_DEPTH);
        options.setMaxAliasesForCollections(MAX_ALIASES);
        options.setAllowDuplicateKeys(false);
        YAMLFactory factory = YAMLFactory.builder().loaderOptions(options).build();
        return new ObjectMapper(factory).enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    }

    /**
     * Parses a {@code SKILL.md} file.
     *
     * @param content the raw file content
     * @return the parsed document
     * @throws SkillParseException if the file has no frontmatter, the frontmatter is not closed, or it is not
     *         a YAML mapping
     */
    public static SkillDocument parse(String content) throws SkillParseException {
        if (content == null) {
            throw new SkillParseException("SKILL.md content is empty.");
        }
        String text = !content.isEmpty() && content.charAt(0) == BOM ? content.substring(1) : content;

        int lineEnd = text.indexOf('\n');
        if (lineEnd < 0 || !DELIMITER.equals(stripCr(text.substring(0, lineEnd)))) {
            throw new SkillParseException("SKILL.md must start with a YAML frontmatter line '---'.");
        }
        int frontmatterStart = lineEnd + 1;
        int lineStart = frontmatterStart;
        while (lineStart <= text.length()) {
            int next = text.indexOf('\n', lineStart);
            int end = next < 0 ? text.length() : next;
            if (DELIMITER.equals(stripCr(text.substring(lineStart, end)))) {
                String frontmatter = text.substring(frontmatterStart, lineStart);
                String body = next < 0 ? "" : text.substring(next + 1);
                return new SkillDocument(frontmatter, parseFrontmatter(frontmatter), body);
            }
            if (next < 0) {
                break;
            }
            lineStart = next + 1;
        }
        throw new SkillParseException("SKILL.md frontmatter is not closed by a line '---'.");
    }

    /**
     * Returns whether the content is a {@code SKILL.md} file with a parsable frontmatter.
     */
    public static boolean isParsable(String content) {
        try {
            parse(content);
            return true;
        } catch (SkillParseException e) {
            return false;
        }
    }

    private static ObjectNode parseFrontmatter(String frontmatter) throws SkillParseException {
        JsonNode node;
        try {
            node = YAML.readTree(frontmatter);
        } catch (IOException | RuntimeException e) {
            throw new SkillParseException("Invalid YAML in SKILL.md frontmatter: " + firstLine(e.getMessage()));
        }
        if (node == null || !node.isObject()) {
            throw new SkillParseException("SKILL.md frontmatter must be a YAML mapping.");
        }
        return (ObjectNode) node;
    }

    private static String stripCr(String line) {
        return line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
    }

    private static String firstLine(String message) {
        if (message == null) {
            return "";
        }
        int nl = message.indexOf('\n');
        return nl < 0 ? message : message.substring(0, nl);
    }

    /**
     * Returns the raw frontmatter text, between the two delimiter lines.
     */
    public String getFrontmatter() {
        return frontmatter;
    }

    /**
     * Returns the parsed frontmatter fields.
     */
    public ObjectNode getFields() {
        return fields;
    }

    /**
     * Returns the body: everything after the closing delimiter line, unchanged.
     */
    public String getBody() {
        return body;
    }

    /**
     * Returns the value of a frontmatter field if it is a string, otherwise {@code null}.
     */
    public String getText(String field) {
        JsonNode value = fields.get(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }

    /**
     * Returns the {@code allowed-tools} tokens, split on whitespace, or an empty array when the field is absent
     * or not a string.
     */
    public String[] getAllowedTools() {
        String tools = getText(ALLOWED_TOOLS);
        if (tools == null || tools.isBlank()) {
            return new String[0];
        }
        return tools.trim().split("\\s+");
    }

    /**
     * Thrown when a {@code SKILL.md} file cannot be parsed.
     */
    public static class SkillParseException extends Exception {

        private static final long serialVersionUID = 1L;

        public SkillParseException(String message) {
            super(message);
        }
    }
}
