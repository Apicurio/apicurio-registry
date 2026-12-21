package io.apicurio.registry.agents.rules.validity;

import io.apicurio.registry.content.ContentHandle;
import io.apicurio.registry.content.TypedContent;
import io.apicurio.registry.rules.validity.ValidityLevel;
import io.apicurio.registry.rules.violation.RuleViolation;
import io.apicurio.registry.rules.violation.RuleViolationException;
import io.apicurio.registry.types.ContentTypes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SkillContentValidatorTest {

    private final SkillContentValidator validator = new SkillContentValidator();

    private static TypedContent skill(String frontmatter) {
        return TypedContent.create(ContentHandle.create("---\n" + frontmatter + "---\nBody\n"),
                ContentTypes.TEXT_MARKDOWN);
    }

    private static String withName(String name) {
        return "name: " + name + "\ndescription: A test skill\n";
    }

    private void assertValid(String frontmatter) {
        assertDoesNotThrow(() -> validator.validate(ValidityLevel.FULL, skill(frontmatter), Map.of()));
    }

    /** Asserts that FULL validation fails with exactly the given violation contexts. */
    private Set<RuleViolation> assertViolations(String frontmatter, String... contexts) {
        RuleViolationException e = assertThrows(RuleViolationException.class,
                () -> validator.validate(ValidityLevel.FULL, skill(frontmatter), Map.of()));
        assertEquals(Stream.of(contexts).sorted().collect(Collectors.toList()),
                e.getCauses().stream().map(RuleViolation::getContext).sorted().collect(Collectors.toList()),
                () -> "Violations: " + e.getCauses());
        return e.getCauses();
    }

    @ParameterizedTest
    @ValueSource(strings = {"pdf-processing", "data-analysis", "code-review", "a", "a1", "1-2-3"})
    void testValidNames(String name) {
        assertValid(withName(name));
    }

    static Stream<Arguments> invalidNames() {
        return Stream.of(
                Arguments.of("PDF-Processing", "Field 'name' may only contain lowercase letters (a-z), digits (0-9) and hyphens."),
                Arguments.of("-pdf", "Field 'name' must not start or end with a hyphen."),
                Arguments.of("pdf-", "Field 'name' must not start or end with a hyphen."),
                Arguments.of("pdf--processing", "Field 'name' must not contain consecutive hyphens."),
                Arguments.of("my_skill", "Field 'name' may only contain lowercase letters (a-z), digits (0-9) and hyphens."),
                Arguments.of("\"\"", "Field 'name' must be 1-64 characters long (it has 0)."),
                Arguments.of("123", "Field 'name' must be a string."),
                Arguments.of("\"" + "a".repeat(65) + "\"", "Field 'name' must be 1-64 characters long (it has 65)."));
    }

    @ParameterizedTest
    @MethodSource("invalidNames")
    void testInvalidNames(String name, String message) {
        Set<RuleViolation> violations = assertViolations(withName(name), "/name");
        assertEquals(message, violations.iterator().next().getDescription());
    }

    @Test
    void testNameBoundaryLength() {
        assertValid(withName("a".repeat(64)));
        assertViolations(withName("a".repeat(65)), "/name");
    }

    @Test
    void testNameWithSeveralProblemsReportsEachRule() {
        // Uppercase and a leading and doubled hyphen: one violation per broken rule.
        assertViolations(withName("-Bad--name"), "/name", "/name", "/name");
    }

    @Test
    void testMissingName() {
        Set<RuleViolation> violations = assertViolations("description: A test skill\n", "/name");
        assertEquals("Missing required field 'name'.", violations.iterator().next().getDescription());
    }

    @Test
    void testMissingDescription() {
        Set<RuleViolation> violations = assertViolations("name: my-skill\n", "/description");
        assertEquals("Missing required field 'description'.", violations.iterator().next().getDescription());
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"\"", "\"   \"", "42", "[a, b]"})
    void testDescriptionMustBeNonEmptyString(String description) {
        Set<RuleViolation> violations = assertViolations("name: my-skill\ndescription: " + description + "\n",
                "/description");
        assertEquals("Field 'description' must be a non-empty string.", violations.iterator().next().getDescription());
    }

    @Test
    void testDescriptionBoundaryLength() {
        assertValid("name: my-skill\ndescription: " + "x".repeat(1024) + "\n");
        Set<RuleViolation> violations = assertViolations("name: my-skill\ndescription: " + "x".repeat(1025) + "\n",
                "/description");
        assertEquals("Field 'description' must be at most 1024 characters long (it has 1025).",
                violations.iterator().next().getDescription());
    }

    @Test
    void testDescriptionLengthCountsCodePoints() {
        // 1024 emoji are 2048 UTF-16 chars but 1024 characters.
        assertValid("name: my-skill\ndescription: " + "\uD83D\uDE00".repeat(1024) + "\n");
    }

    @Test
    void testCompatibilityBoundaryLength() {
        assertValid(withName("my-skill") + "compatibility: " + "x".repeat(500) + "\n");
        assertViolations(withName("my-skill") + "compatibility: " + "x".repeat(501) + "\n", "/compatibility");
        assertViolations(withName("my-skill") + "compatibility: \"\"\n", "/compatibility");
        assertViolations(withName("my-skill") + "compatibility: 3\n", "/compatibility");
    }

    @Test
    void testLicenseMustBeString() {
        assertValid(withName("my-skill") + "license: Proprietary. LICENSE.txt has complete terms\n");
        assertViolations(withName("my-skill") + "license: [MIT, Apache-2.0]\n", "/license");
    }

    @Test
    void testMetadataMustMapStringsToStrings() {
        assertValid(withName("my-skill") + "metadata:\n  author: example-org\n  version: \"1.0\"\n");
        Set<RuleViolation> violations = assertViolations(
                withName("my-skill") + "metadata:\n  author: example-org\n  version: 1.0\n  a/b: true\n  nested: {x: y}\n",
                "/metadata/version", "/metadata/a~1b", "/metadata/nested");
        assertEquals(3, violations.size());
        assertViolations(withName("my-skill") + "metadata: [a, b]\n", "/metadata");
    }

    @Test
    void testAllowedToolsMustBeSpaceSeparatedString() {
        assertValid(withName("my-skill") + "allowed-tools: Bash(git:*) Bash(jq:*) Read\n");
        Set<RuleViolation> violations = assertViolations(withName("my-skill") + "allowed-tools:\n  - Bash\n  - Read\n",
                "/allowed-tools");
        assertEquals("Field 'allowed-tools' must be a space-separated string of tool names, not a list or other value.",
                violations.iterator().next().getDescription());
    }

    @Test
    void testEveryBrokenFieldIsReportedSeparately() {
        assertViolations("name: Bad_Name\nlicense: 1\ncompatibility: \"\"\nmetadata: x\nallowed-tools: [a]\n",
                "/name", "/description", "/license", "/compatibility", "/metadata", "/allowed-tools");
    }

    @Test
    void testUnknownFieldsAreRejectedUnderFull() {
        Set<RuleViolation> violations = assertViolations(withName("my-skill") + "unknown_field: should not be here\n",
                "/unknown_field");
        assertEquals("Unexpected frontmatter field 'unknown_field'. Put additional properties under 'metadata'.",
                violations.iterator().next().getDescription());
    }

    @Test
    void testSyntaxOnlyAcceptsParsableFrontmatterWithBrokenFields() {
        assertDoesNotThrow(() -> validator.validate(ValidityLevel.SYNTAX_ONLY,
                skill("name: Bad--Name\nallowed-tools: [a]\n"), Map.of()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"# Just Markdown\n", "---\nname: [broken\n---\n", "---\nname: a\n"})
    void testSyntaxOnlyRejectsUnparsableContent(String content) {
        RuleViolationException e = assertThrows(RuleViolationException.class, () -> validator.validate(
                ValidityLevel.SYNTAX_ONLY, TypedContent.create(ContentHandle.create(content), ContentTypes.TEXT_MARKDOWN),
                Map.of()));
        assertEquals(1, e.getCauses().size());
        assertEquals("", e.getCauses().iterator().next().getContext());
    }

    @ParameterizedTest
    @EnumSource(value = ValidityLevel.class, names = {"SYNTAX_ONLY", "FULL"})
    void testAnchorsAndAliasesAreRejected(ValidityLevel level) {
        RuleViolationException e = assertThrows(RuleViolationException.class, () -> validator.validate(level,
                skill("name: &n my-skill\ndescription: *n\n"), Map.of()));
        assertEquals(List.of("/description", "/name"), e.getCauses().stream().map(RuleViolation::getContext)
                .sorted().collect(Collectors.toList()));
        assertEquals(Set.of("YAML anchors and aliases are not allowed in SKILL.md frontmatter."),
                e.getCauses().stream().map(RuleViolation::getDescription).collect(Collectors.toSet()));

        RuleViolationException root = assertThrows(RuleViolationException.class, () -> validator.validate(level,
                skill("&root\nname: my-skill\ndescription: d\n"), Map.of()));
        assertEquals("/", root.getCauses().iterator().next().getContext());
    }

    @Test
    void testStarsAndAmpersandsInValuesAreValid() {
        assertValid(withName("my-skill") + "license: R&D *internal*\nallowed-tools: Bash(git:*) Read\n"
                + "metadata:\n  note: \"a & b * c\"\n");
        assertValid("name: my-skill\ndescription: \"Use *bold* text & links\"\n");
    }

    @Test
    void testNoneSkipsValidation() {
        assertDoesNotThrow(() -> validator.validate(ValidityLevel.NONE,
                TypedContent.create(ContentHandle.create("not a skill"), ContentTypes.TEXT_MARKDOWN), Map.of()));
    }

    /**
     * Validator cases ported from skills-ref tests/test_validator.py (Apache-2.0, agentskills/agentskills
     * 83021e2). Not ported: the i18n name cases (skills-ref accepts any Unicode lowercase letter; this
     * registry follows the a-z/0-9 rule agreed for #10117), the directory-name cases (covered by the
     * artifact ID rule) and the NFKC case.
     */
    static Stream<Arguments> skillsRefCases() {
        return Stream.of(
                Arguments.of("valid_skill", "name: my-skill\ndescription: A test skill\n", new String[0]),
                Arguments.of("invalid_name_uppercase", "name: MySkill\ndescription: A test skill\n",
                        new String[] {"/name"}),
                Arguments.of("name_too_long", "name: " + "a".repeat(70) + "\ndescription: A test skill\n",
                        new String[] {"/name"}),
                Arguments.of("name_leading_hyphen", "name: -my-skill\ndescription: A test skill\n",
                        new String[] {"/name"}),
                Arguments.of("name_consecutive_hyphens", "name: my--skill\ndescription: A test skill\n",
                        new String[] {"/name"}),
                Arguments.of("name_invalid_characters", "name: my_skill\ndescription: A test skill\n",
                        new String[] {"/name"}),
                Arguments.of("unexpected_fields",
                        "name: my-skill\ndescription: A test skill\nunknown_field: should not be here\n",
                        new String[] {"/unknown_field"}),
                Arguments.of("valid_with_all_fields",
                        "name: my-skill\ndescription: A test skill\nlicense: MIT\nmetadata:\n  author: Test\n",
                        new String[0]),
                Arguments.of("allowed_tools_accepted",
                        "name: my-skill\ndescription: A test skill\nallowed-tools: Bash(jq:*) Bash(git:*)\n",
                        new String[0]),
                Arguments.of("description_too_long", "name: my-skill\ndescription: " + "x".repeat(1100) + "\n",
                        new String[] {"/description"}),
                Arguments.of("valid_compatibility",
                        "name: my-skill\ndescription: A test skill\ncompatibility: Requires Python 3.11+\n",
                        new String[0]),
                Arguments.of("compatibility_too_long",
                        "name: my-skill\ndescription: A test skill\ncompatibility: " + "x".repeat(550) + "\n",
                        new String[] {"/compatibility"}));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("skillsRefCases")
    void testSkillsRefCases(String caseName, String frontmatter, String[] contexts) {
        if (contexts.length == 0) {
            assertValid(frontmatter);
        } else {
            assertViolations(frontmatter, contexts);
        }
    }
}
