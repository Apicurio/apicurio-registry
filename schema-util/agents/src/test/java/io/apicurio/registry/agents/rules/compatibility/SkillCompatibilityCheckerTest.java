package io.apicurio.registry.agents.rules.compatibility;

import io.apicurio.registry.content.ContentHandle;
import io.apicurio.registry.content.TypedContent;
import io.apicurio.registry.rules.compatibility.CompatibilityDifference;
import io.apicurio.registry.rules.compatibility.CompatibilityExecutionResult;
import io.apicurio.registry.rules.compatibility.CompatibilityLevel;
import io.apicurio.registry.rules.violation.UnprocessableSchemaException;
import io.apicurio.registry.types.ContentTypes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static io.apicurio.registry.rules.compatibility.CompatibilityLevel.BACKWARD;
import static io.apicurio.registry.rules.compatibility.CompatibilityLevel.BACKWARD_TRANSITIVE;
import static io.apicurio.registry.rules.compatibility.CompatibilityLevel.FORWARD;
import static io.apicurio.registry.rules.compatibility.CompatibilityLevel.FORWARD_TRANSITIVE;
import static io.apicurio.registry.rules.compatibility.CompatibilityLevel.FULL;
import static io.apicurio.registry.rules.compatibility.CompatibilityLevel.FULL_TRANSITIVE;
import static io.apicurio.registry.rules.compatibility.CompatibilityLevel.NONE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * One test per row of the SKILL compatibility table, at every level.
 */
class SkillCompatibilityCheckerTest {

    private static final String BASE = skill("pdf-processing", "Handle PDFs.", "Bash(git:*) Read", "MIT",
            "Needs git", "  author: a\n", "Body\n");

    private final SkillCompatibilityChecker checker = new SkillCompatibilityChecker();

    private static String skill(String name, String description, String tools, String license, String compat,
            String metadata, String body) {
        StringBuilder sb = new StringBuilder("---\nname: ").append(name).append("\ndescription: ").append(description)
                .append('\n');
        if (license != null) {
            sb.append("license: ").append(license).append('\n');
        }
        if (compat != null) {
            sb.append("compatibility: ").append(compat).append('\n');
        }
        if (metadata != null) {
            sb.append("metadata:\n").append(metadata);
        }
        if (tools != null) {
            sb.append("allowed-tools: ").append(tools).append('\n');
        }
        return sb.append("---\n").append(body).toString();
    }

    private static TypedContent content(String text) {
        return TypedContent.create(ContentHandle.create(text), ContentTypes.TEXT_MARKDOWN);
    }

    private List<String> contexts(CompatibilityLevel level, String proposed, String... existing) {
        CompatibilityExecutionResult result = checker.testCompatibility(level,
                Stream.of(existing).map(SkillCompatibilityCheckerTest::content).collect(Collectors.toList()),
                content(proposed), Map.of());
        return result.getIncompatibleDifferences().stream().map(CompatibilityDifference::asRuleViolation)
                .map(v -> v.getContext()).sorted().collect(Collectors.toList());
    }

    static Stream<Arguments> table() {
        String renamed = BASE.replace("name: pdf-processing", "name: pdf-tools");
        String toolRemoved = BASE.replace("Bash(git:*) Read", "Read");
        String toolAdded = BASE.replace("Bash(git:*) Read", "Bash(git:*) Read Write");
        String toolNarrowed = BASE.replace("Bash(git:*)", "Bash(git:status)");
        String toolsReordered = BASE.replace("Bash(git:*) Read", "Read   Bash(git:*)");
        String otherFields = skill("pdf-processing", "Extract text from PDFs.", "Bash(git:*) Read", "Apache-2.0",
                "Needs git and jq", "  author: b\n  version: \"2\"\n", "# New body\n\n---\n");
        String optionalRemoved = skill("pdf-processing", "Handle PDFs.", "Bash(git:*) Read", null, null, null,
                "Body\n");
        List<String> name = List.of("/name");
        List<String> tools = List.of("/allowed-tools");
        List<String> none = List.of();
        return Stream.of(
                // row, proposed, BACKWARD, FORWARD, FULL
                Arguments.of("name change", renamed, name, name, name),
                Arguments.of("tool removed", toolRemoved, tools, none, tools),
                Arguments.of("tool added (permission expansion)", toolAdded, none, tools, tools),
                Arguments.of("tool narrowed (exact token comparison)", toolNarrowed, tools, tools,
                        List.of("/allowed-tools", "/allowed-tools")),
                Arguments.of("tools reordered or re-spaced", toolsReordered, none, none, none),
                Arguments.of("description, body, metadata, license, compatibility changed", otherFields, none, none,
                        none),
                Arguments.of("optional fields removed", optionalRemoved, none, none, none));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("table")
    void testCompatibilityTable(String row, String proposed, List<String> backward, List<String> forward,
            List<String> full) {
        assertEquals(backward, contexts(BACKWARD, proposed, BASE), "BACKWARD");
        assertEquals(forward, contexts(FORWARD, proposed, BASE), "FORWARD");
        assertEquals(full, contexts(FULL, proposed, BASE), "FULL");
        assertEquals(backward, contexts(BACKWARD_TRANSITIVE, proposed, BASE, BASE), "BACKWARD_TRANSITIVE");
        assertEquals(forward, contexts(FORWARD_TRANSITIVE, proposed, BASE, BASE), "FORWARD_TRANSITIVE");
        assertEquals(full, contexts(FULL_TRANSITIVE, proposed, BASE, BASE), "FULL_TRANSITIVE");
        assertEquals(List.of(), contexts(NONE, proposed, BASE), "NONE");
    }

    @Test
    void testTransitiveChecksEveryEarlierVersion() {
        String v1 = BASE;
        String v2 = BASE.replace("Bash(git:*) Read", "Bash(git:*) Read Write");
        String v3 = BASE.replace("Bash(git:*) Read", "Read Write");
        // v3 keeps every tool of v2 except Bash(git:*), which v1 also had: one difference, from both.
        assertEquals(List.of("/allowed-tools"), contexts(BACKWARD, v3, v1, v2));
        assertEquals(List.of("/allowed-tools"), contexts(BACKWARD_TRANSITIVE, v3, v1, v2));
        // Only v2 is compared under BACKWARD: removing Write from v2 is breaking, v1 never had it.
        String v4 = BASE;
        assertEquals(List.of("/allowed-tools"), contexts(BACKWARD, v4, v1, v2));
        assertEquals(List.of(), contexts(BACKWARD, v4, v2, v1));
    }

    @Test
    void testDifferenceMessagesNameTheTool() {
        CompatibilityExecutionResult result = checker.testCompatibility(BACKWARD, List.of(content(BASE)),
                content(BASE.replace("Bash(git:*) Read", "Read")), Map.of());
        assertEquals(List.of("Tool 'Bash(git:*)' is in 'allowed-tools' of one version but not the other. Removing a"
                + " pre-approved tool breaks BACKWARD compatibility; adding one expands the skill's permissions and"
                + " breaks FORWARD compatibility."),
                result.getIncompatibleDifferences().stream().map(d -> d.asRuleViolation().getDescription())
                        .collect(Collectors.toList()));
    }

    @Test
    void testUnparsableContentIsUnprocessable() {
        assertThrows(UnprocessableSchemaException.class, () -> checker.testCompatibility(BACKWARD,
                List.of(content(BASE)), content("# not a skill"), Map.of()));
    }
}
