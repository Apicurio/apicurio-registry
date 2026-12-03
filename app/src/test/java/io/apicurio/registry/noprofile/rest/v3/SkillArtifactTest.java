package io.apicurio.registry.noprofile.rest.v3;

import io.apicurio.registry.AbstractResourceTestBase;
import io.apicurio.registry.cdi.Current;
import io.apicurio.registry.rest.client.models.CreateArtifact;
import io.apicurio.registry.rest.client.models.CreateArtifactResponse;
import io.apicurio.registry.rest.client.models.CreateGroup;
import io.apicurio.registry.rest.client.models.CreateVersion;
import io.apicurio.registry.rest.client.models.ProblemDetails;
import io.apicurio.registry.rest.client.models.RuleViolationProblemDetails;
import io.apicurio.registry.rest.client.models.VersionContent;
import io.apicurio.registry.rules.compatibility.CompatibilityLevel;
import io.apicurio.registry.rules.validity.ValidityLevel;
import io.apicurio.registry.storage.RegistryStorage;
import io.apicurio.registry.storage.dto.ArtifactSearchResultsDto;
import io.apicurio.registry.storage.dto.OrderBy;
import io.apicurio.registry.storage.dto.OrderDirection;
import io.apicurio.registry.storage.dto.SearchFilter;
import io.apicurio.registry.storage.dto.SearchedArtifactDto;
import io.apicurio.registry.types.ArtifactType;
import io.apicurio.registry.types.ContentTypes;
import io.apicurio.registry.types.RuleType;
import io.apicurio.registry.utils.tests.TestUtils;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * End-to-end tests of the SKILL artifact type through the v3 REST API: the artifact ID is bound to the
 * skill's {@code name}, rules apply, and structured elements are searchable.
 */
@QuarkusTest
public class SkillArtifactTest extends AbstractResourceTestBase {

    @Inject
    @Current
    RegistryStorage storage;

    private static String skill(String name, String tools) {
        return "---\nname: " + name + "\ndescription: Extract text from PDF files. Use when handling PDFs.\n"
                + "license: Apache-2.0\nallowed-tools: " + tools + "\n---\n# PDF processing\n\n---\n\n"
                + "```yaml\n---\nname: not-the-skill\n---\n```\n";
    }

    private static String newGroupId() {
        return "skills-" + UUID.randomUUID();
    }

    private static CreateArtifact createRequest(String artifactId, String content) {
        CreateArtifact createArtifact = new CreateArtifact();
        createArtifact.setArtifactId(artifactId);
        CreateVersion firstVersion = new CreateVersion();
        VersionContent versionContent = new VersionContent();
        versionContent.setContent(content);
        versionContent.setContentType(ContentTypes.TEXT_MARKDOWN);
        firstVersion.setContent(versionContent);
        createArtifact.setFirstVersion(firstVersion);
        return createArtifact;
    }

    private static CreateVersion versionRequest(String content) {
        CreateVersion version = new CreateVersion();
        VersionContent versionContent = new VersionContent();
        versionContent.setContent(content);
        versionContent.setContentType(ContentTypes.TEXT_MARKDOWN);
        version.setContent(versionContent);
        return version;
    }

    @Test
    public void testCreateWithoutArtifactIdUsesSkillName() throws Exception {
        String groupId = newGroupId();
        CreateArtifactResponse response = clientV3.groups().byGroupId(groupId).artifacts()
                .post(createRequest(null, skill("pdf-processing", "Bash(git:*) Read")));

        Assertions.assertEquals("pdf-processing", response.getArtifact().getArtifactId());
        Assertions.assertEquals(ArtifactType.SKILL, response.getArtifact().getArtifactType());
        String stored = new String(clientV3.groups().byGroupId(groupId).artifacts().byArtifactId("pdf-processing")
                .versions().byVersionExpression("1").content().get().readAllBytes());
        Assertions.assertEquals(skill("pdf-processing", "Bash(git:*) Read"), stored);
    }

    @Test
    public void testCreateWithMatchingArtifactIdIsAccepted() throws Exception {
        String groupId = newGroupId();
        CreateArtifactResponse response = clientV3.groups().byGroupId(groupId).artifacts()
                .post(createRequest("pdf-processing", skill("pdf-processing", "Read")));
        Assertions.assertEquals("pdf-processing", response.getArtifact().getArtifactId());
    }

    @Test
    public void testCreateWithMismatchingArtifactIdIsRejected() throws Exception {
        String groupId = newGroupId();
        RuleViolationProblemDetails error = Assertions.assertThrows(RuleViolationProblemDetails.class,
                () -> clientV3.groups().byGroupId(groupId).artifacts()
                        .post(createRequest("my-pdf-skill", skill("pdf-processing", "Read"))));
        Assertions.assertEquals(400, error.getStatus());
        Assertions.assertEquals("InvalidArtifactIdException: The artifact ID 'my-pdf-skill' must match the name declared"
                + " in the content ('pdf-processing') for artifacts of this type. Omit the artifact ID to use the"
                + " declared name.",
                error.getDetail());

        ProblemDetails notFound = Assertions.assertThrows(ProblemDetails.class,
                () -> clientV3.groups().byGroupId(groupId).artifacts().byArtifactId("my-pdf-skill").get());
        Assertions.assertEquals(404, notFound.getStatus());
    }

    @Test
    public void testNewVersionWithDifferentNameIsRejected() throws Exception {
        String groupId = newGroupId();
        clientV3.groups().byGroupId(groupId).artifacts().post(createRequest(null, skill("pdf-processing", "Read")));

        RuleViolationProblemDetails error = Assertions.assertThrows(RuleViolationProblemDetails.class,
                () -> clientV3.groups().byGroupId(groupId).artifacts().byArtifactId("pdf-processing").versions()
                        .post(versionRequest(skill("pdf-tools", "Read"))));
        Assertions.assertEquals(400, error.getStatus());
        Assertions.assertEquals("InvalidArtifactIdException: The artifact ID 'pdf-processing' must match the name declared"
                + " in the content ('pdf-tools') for artifacts of this type. Omit the artifact ID to use the declared"
                + " name.", error.getDetail());
        Assertions.assertEquals(1, clientV3.groups().byGroupId(groupId).artifacts().byArtifactId("pdf-processing")
                .versions().get().getCount());
    }

    @Test
    public void testAnchorsAreRejectedWithoutRules() throws Exception {
        String groupId = newGroupId();
        String anchored = "---\nname: &n pdf-processing\ndescription: *n\n---\nBody\n";
        RuleViolationProblemDetails error = Assertions.assertThrows(RuleViolationProblemDetails.class,
                () -> clientV3.groups().byGroupId(groupId).artifacts().post(createRequest(null, anchored)));
        Assertions.assertEquals(400, error.getStatus());
        Assertions.assertEquals("InvalidArtifactIdException: The artifact ID of this type is the name declared in"
                + " the content, which cannot be determined: YAML anchors and aliases are not allowed in SKILL.md"
                + " frontmatter.", error.getDetail());
        assertGroupIsEmpty(groupId);
    }

    @Test
    public void testUnparsableSkillWithoutIdIsRejected() throws Exception {
        String groupId = newGroupId();
        CreateArtifact request = createRequest(null, "# Just Markdown, no frontmatter\n");
        request.setArtifactType(ArtifactType.SKILL);
        RuleViolationProblemDetails error = Assertions.assertThrows(RuleViolationProblemDetails.class,
                () -> clientV3.groups().byGroupId(groupId).artifacts().post(request));
        Assertions.assertEquals(400, error.getStatus());
        Assertions.assertEquals("InvalidArtifactIdException: The artifact ID of this type is the name declared in"
                + " the content, which cannot be determined: SKILL.md must start with a YAML frontmatter line"
                + " '---'.", error.getDetail());
        assertGroupIsEmpty(groupId);
    }

    private void assertGroupIsEmpty(String groupId) throws Exception {
        Assertions.assertEquals(0, clientV3.search().artifacts().get(config -> config.queryParameters.groupId = groupId)
                .getCount());
    }

    @Test
    public void testOtherTypesKeepExplicitArtifactIds() throws Exception {
        String groupId = newGroupId();
        String content = "{\"name\": \"some-tool\", \"description\": \"d\", \"inputSchema\": {\"type\": \"object\"}}";
        CreateArtifactResponse response = createArtifact(groupId, "a-different-id", ArtifactType.MCP_TOOL, content,
                ContentTypes.APPLICATION_JSON);
        Assertions.assertEquals("a-different-id", response.getArtifact().getArtifactId());
    }

    @Test
    public void testValidityRuleReportsEachField() throws Exception {
        String groupId = newGroupId();
        CreateGroup group = new CreateGroup();
        group.setGroupId(groupId);
        clientV3.groups().post(group);
        createGroupRule(groupId, RuleType.VALIDITY, ValidityLevel.FULL.name());

        String invalid = "---\nname: pdf--processing\ndescription: d\nallowed-tools:\n  - Read\n---\nBody\n";
        RuleViolationProblemDetails error = Assertions.assertThrows(RuleViolationProblemDetails.class,
                () -> clientV3.groups().byGroupId(groupId).artifacts().post(createRequest(null, invalid)));
        Assertions.assertEquals(400, error.getStatus());
        Assertions.assertEquals(List.of("/allowed-tools", "/name"), error.getCauses().stream()
                .map(c -> c.getContext()).sorted().collect(Collectors.toList()));
    }

    @Test
    public void testBackwardRuleRejectsRemovedToolAndAllowsAddedTool() throws Exception {
        String groupId = newGroupId();
        clientV3.groups().byGroupId(groupId).artifacts()
                .post(createRequest(null, skill("pdf-processing", "Bash(git:*) Read")));
        createArtifactRule(groupId, "pdf-processing", RuleType.COMPATIBILITY, CompatibilityLevel.BACKWARD.name());

        RuleViolationProblemDetails error = Assertions.assertThrows(RuleViolationProblemDetails.class,
                () -> clientV3.groups().byGroupId(groupId).artifacts().byArtifactId("pdf-processing").versions()
                        .post(versionRequest(skill("pdf-processing", "Read"))));
        Assertions.assertEquals(400, error.getStatus());
        Assertions.assertEquals(1, error.getCauses().size());
        Assertions.assertEquals("/allowed-tools", error.getCauses().get(0).getContext());

        var added = clientV3.groups().byGroupId(groupId).artifacts().byArtifactId("pdf-processing").versions()
                .post(versionRequest(skill("pdf-processing", "Bash(git:*) Read Write")));
        Assertions.assertEquals("2", added.getVersion());
    }

    @Test
    public void testFullRuleRejectsAddedTool() throws Exception {
        String groupId = newGroupId();
        clientV3.groups().byGroupId(groupId).artifacts().post(createRequest(null, skill("pdf-processing", "Read")));
        createArtifactRule(groupId, "pdf-processing", RuleType.COMPATIBILITY, CompatibilityLevel.FULL.name());

        RuleViolationProblemDetails error = Assertions.assertThrows(RuleViolationProblemDetails.class,
                () -> clientV3.groups().byGroupId(groupId).artifacts().byArtifactId("pdf-processing").versions()
                        .post(versionRequest(skill("pdf-processing", "Read Write"))));
        Assertions.assertEquals(400, error.getStatus());
        Assertions.assertEquals("/allowed-tools", error.getCauses().get(0).getContext());
    }

    /**
     * The v3 artifact search endpoint has no structure filter (version search needs the search index), so the
     * structured index is checked through storage, as the agent discovery endpoints use it.
     */
    @Test
    public void testSearchByAllowedTool() throws Exception {
        String groupId = newGroupId();
        clientV3.groups().byGroupId(groupId).artifacts()
                .post(createRequest(null, skill("pdf-processing", "Bash(git:*) Read")));
        clientV3.groups().byGroupId(groupId).artifacts().post(createRequest(null, skill("code-review", "Read")));

        TestUtils.retry(() -> {
            Assertions.assertEquals(List.of("pdf-processing"), searchByStructure(groupId, "skill:tool:Bash(git:*)"));
            Assertions.assertEquals(List.of("code-review", "pdf-processing"),
                    searchByStructure(groupId, "skill:tool:read"));
            Assertions.assertEquals(List.of("code-review", "pdf-processing"),
                    searchByStructure(groupId, "skill:license:apache-2.0"));
            Assertions.assertEquals(List.of(), searchByStructure(groupId, "skill:tool:Write"));
        });
    }

    private List<String> searchByStructure(String groupId, String structure) {
        ArtifactSearchResultsDto results = storage.searchArtifacts(
                Set.of(SearchFilter.ofGroupId(groupId), SearchFilter.ofStructure(structure)),
                OrderBy.artifactId, OrderDirection.asc, 0, 10, false);
        return results.getArtifacts().stream().map(SearchedArtifactDto::getArtifactId).collect(Collectors.toList());
    }
}
