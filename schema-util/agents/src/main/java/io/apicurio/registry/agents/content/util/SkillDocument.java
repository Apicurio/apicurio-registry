package io.apicurio.registry.agents.content.util;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.events.AliasEvent;
import org.yaml.snakeyaml.events.CollectionEndEvent;
import org.yaml.snakeyaml.events.CollectionStartEvent;
import org.yaml.snakeyaml.events.Event;
import org.yaml.snakeyaml.events.NodeEvent;
import org.yaml.snakeyaml.events.ScalarEvent;
import org.yaml.snakeyaml.events.StreamEndEvent;
import org.yaml.snakeyaml.parser.Parser;
import org.yaml.snakeyaml.parser.ParserImpl;
import org.yaml.snakeyaml.reader.StreamReader;

import java.io.IOException;
import java.io.StringReader;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * A parsed Agent Skill {@code SKILL.md} file (https://agentskills.io/specification): YAML frontmatter followed
 * by a Markdown body.
 * <p>
 * The file must start with a line that is exactly {@code ---}, optionally preceded by a UTF-8 byte order mark.
 * The frontmatter ends at the first later line that is exactly {@code ---}; everything after that line is the
 * body, kept as written. Lines may end with LF or CRLF. A {@code ---} line in the body, such as a Markdown
 * horizontal rule or a YAML document marker in a fenced block, is therefore part of the body.
 * <p>
 * The frontmatter is parsed into a JSON tree only: YAML tags never instantiate Java types, duplicate keys are
 * rejected and the size and nesting depth are bounded. The YAML parser does not resolve aliases (it reports the
 * anchor name instead of the anchored value), so the tree of a frontmatter that uses anchors or aliases is wrong;
 * {@link #getAnchorFields()} lists the fields where they occur, so that the validator can reject them.
 */
public final class SkillDocument {

    public static final String NAME = "name";
    public static final String DESCRIPTION = "description";
    public static final String LICENSE = "license";
    public static final String COMPATIBILITY = "compatibility";
    public static final String METADATA = "metadata";
    public static final String ALLOWED_TOOLS = "allowed-tools";

    /** Reported for frontmatter that uses YAML anchors or aliases. */
    public static final String ANCHORS_NOT_ALLOWED = "YAML anchors and aliases are not allowed in SKILL.md frontmatter.";

    private static final String DELIMITER = "---";
    private static final char BOM = '\uFEFF';
    private static final int MAX_FRONTMATTER_CODE_POINTS = 64 * 1024;
    private static final int MAX_NESTING_DEPTH = 10;
    private static final int MAX_ALIASES = 10;

    private static final ObjectMapper YAML = createYamlMapper();

    private final String frontmatter;
    private final ObjectNode fields;
    private final String body;
    private final Set<String> anchorFields;

    private SkillDocument(String frontmatter, ObjectNode fields, String body, Set<String> anchorFields) {
        this.frontmatter = frontmatter;
        this.fields = fields;
        this.body = body;
        this.anchorFields = anchorFields;
    }

    private static LoaderOptions loaderOptions() {
        LoaderOptions options = new LoaderOptions();
        options.setCodePointLimit(MAX_FRONTMATTER_CODE_POINTS);
        options.setNestingDepthLimit(MAX_NESTING_DEPTH);
        options.setMaxAliasesForCollections(MAX_ALIASES);
        options.setAllowDuplicateKeys(false);
        return options;
    }

    private static ObjectMapper createYamlMapper() {
        YAMLFactory factory = YAMLFactory.builder().loaderOptions(loaderOptions()).build();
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
                return new SkillDocument(frontmatter, parseFrontmatter(frontmatter), body,
                        findAnchors(frontmatter));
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

    /**
     * Walks the YAML events and returns the top-level fields whose key or value carries an anchor ({@code &x})
     * or is an alias ({@code *x}). An empty string stands for the frontmatter mapping itself. Working on parser
     * events means that a {@code *} or {@code &} inside a scalar, such as {@code Bash(git:*)}, is not mistaken
     * for one.
     */
    private static Set<String> findAnchors(String frontmatter) throws SkillParseException {
        // Jackson's YAML parser does not report scalar anchors, so read SnakeYAML's events. Parsing events
        // constructs no objects.
        Set<String> found = new LinkedHashSet<>();
        Parser parser = new ParserImpl(new StreamReader(new StringReader(frontmatter)), loaderOptions());
        int depth = 0;
        boolean expectingKey = true;
        String topLevelField = "";
        try {
            while (parser.peekEvent() != null) {
                Event event = parser.getEvent();
                boolean start = event instanceof CollectionStartEvent;
                boolean end = event instanceof CollectionEndEvent;
                boolean node = event instanceof NodeEvent;
                if (depth == 1 && node && expectingKey && event instanceof ScalarEvent scalar) {
                    topLevelField = scalar.getValue();
                }
                if (event instanceof AliasEvent || (node && ((NodeEvent) event).getAnchor() != null)) {
                    found.add(depth == 0 ? "" : topLevelField);
                }
                if (start) {
                    depth++;
                } else if (end) {
                    depth--;
                }
                if (depth == 1 && (node && !start || end)) {
                    // A key or value at the top level is complete.
                    expectingKey = !expectingKey;
                }
                if (event instanceof StreamEndEvent) {
                    break;
                }
            }
        } catch (RuntimeException e) {
            throw new SkillParseException("Invalid YAML in SKILL.md frontmatter: " + firstLine(e.getMessage()));
        }
        return Collections.unmodifiableSet(found);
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
     * Returns the top-level fields that contain YAML anchors or aliases; {@code ""} stands for the frontmatter
     * mapping itself. Empty when the frontmatter uses none.
     */
    public Set<String> getAnchorFields() {
        return anchorFields;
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
