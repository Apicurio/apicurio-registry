package io.apicurio.registry.agents.noprofile.rest.aicatalog;

import io.apicurio.registry.AbstractResourceTestBase;
import io.apicurio.registry.cdi.Current;
import io.apicurio.registry.content.ContentHandle;
import io.apicurio.registry.rest.client.models.CreateArtifact;
import io.apicurio.registry.rest.client.models.CreateVersion;
import io.apicurio.registry.rest.client.models.EditableArtifactMetaData;
import io.apicurio.registry.rest.client.models.Labels;
import io.apicurio.registry.rest.client.models.VersionContent;
import io.apicurio.registry.rest.client.models.VersionState;
import io.apicurio.registry.rest.client.models.WrappedVersionState;
import io.apicurio.registry.storage.RegistryStorage;
import io.apicurio.registry.storage.dto.ContentWrapperDto;
import io.apicurio.registry.storage.dto.EditableArtifactMetaDataDto;
import io.apicurio.registry.storage.dto.EditableVersionMetaDataDto;
import io.apicurio.registry.types.ArtifactType;
import io.apicurio.registry.types.ContentTypes;
import io.apicurio.registry.utils.tests.TestUtils;

import jakarta.inject.Inject;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import org.eclipse.microprofile.config.ConfigProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;

/**
 * Tests for the AI Catalog (ai-catalog.io) well-known endpoint.
 */
@QuarkusTest
@TestProfile(AiCatalogEnabledProfile.class)
public class WellKnownAiCatalogTest extends AbstractResourceTestBase {

    @Inject
    @Current
    RegistryStorage storage;

    private String serverRootUrl;

    @BeforeEach
    public void setUpWellKnown() {
        int port = ConfigProvider.getConfig().getValue("quarkus.http.test-port", Integer.class);
        serverRootUrl = "http://localhost:" + port;
    }

    private RequestSpecification givenAtRoot() {
        return RestAssured.given().baseUri(serverRootUrl);
    }

    private static final String AGENT_CARD_CONTENT = """
            {
                "name": "CatalogAgent",
                "description": "An agent listed in the AI catalog",
                "version": "1.2.3",
                "supportedInterfaces": [
                    { "url": "https://example.com/agent", "protocolBinding": "http+json", "protocolVersion": "1.0" }
                ],
                "capabilities": {
                    "streaming": true
                },
                "skills": [
                    {
                        "id": "catalog-skill",
                        "name": "Catalog Skill",
                        "description": "A skill used for catalog tests",
                        "tags": ["catalog"]
                    }
                ],
                "defaultInputModes": ["text"],
                "defaultOutputModes": ["text"]
            }
            """;

    private static final String MCP_TOOL_CONTENT = """
            {
                "name": "catalog_lookup",
                "title": "Catalog Lookup",
                "description": "Look up entries in the product catalog",
                "inputSchema": {
                    "type": "object",
                    "properties": {
                        "query": { "type": "string" }
                    },
                    "required": ["query"]
                }
            }
            """;

    /**
     * Address forwarding is off by default, so a client cannot choose the publisher or the links of the
     * catalog with forwarded headers. {@link WellKnownForwardedHeadersTest} covers it being on.
     */
    @Test
    public void testForwardedHeadersAreIgnoredByDefault() {
        String authority = serverRootUrl.substring("http://".length());

        givenAtRoot()
                .when()
                .header("X-Forwarded-Host", "attacker.example")
                .header("X-Forwarded-Proto", "https")
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(200)
                .body("host.identifier", equalTo(authority))
                .body("entries.find { it.type == 'application/ai-registry+json' }.identifier",
                        startsWith("urn:air:" + authority + ":"))
                .body("entries.find { it.type == 'application/ai-registry+json' }.url",
                        equalTo(serverRootUrl + "/.well-known/ard/search"));
    }

    @Test
    public void testGetAiCatalog() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String agentId = "aicat-agent-" + TestUtils.generateArtifactId().replace("-", "");
        String toolId = "aicat-tool-" + TestUtils.generateArtifactId().replace("-", "");

        createAgentCard(groupId, agentId, AGENT_CARD_CONTENT);
        createMcpTool(groupId, toolId, MCP_TOOL_CONTENT);

        givenAtRoot()
                .when()
                .contentType(ContentType.JSON)
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(200)
                .body("specVersion", equalTo("1.0"))
                .body("host.displayName", equalTo("Apicurio Registry"))
                .body("host.identifier", startsWith("localhost:"))
                .body("entries.identifier", hasItem(startsWith("urn:air:localhost:")))
                .body("entries.find { it.url.endsWith('" + groupId + "/" + agentId + "') }.type",
                        equalTo("application/a2a-agent-card+json"))
                .body("entries.find { it.url.endsWith('" + groupId + "/" + toolId + "') }.type",
                        equalTo("application/mcp-server-card+json"));
    }

    @Test
    public void testGetAiCatalogEntryDetails() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String agentId = "aicat-detail-" + TestUtils.generateArtifactId().replace("-", "");

        createAgentCard(groupId, agentId, AGENT_CARD_CONTENT);

        givenAtRoot()
                .when()
                .contentType(ContentType.JSON)
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(200)
                // displayName comes from the card's own "name" when the artifact has none
                .body("entries.find { it.url.endsWith('" + groupId + "/" + agentId + "') }.displayName",
                        equalTo("CatalogAgent"))
                // version comes from the card's own "version"
                .body("entries.find { it.url.endsWith('" + groupId + "/" + agentId + "') }.version",
                        equalTo("1.2.3"))
                // capabilities are the agent card skill ids
                .body("entries.find { it.url.endsWith('" + groupId + "/" + agentId + "') }.capabilities",
                        hasItem("catalog-skill"))
                // identifier groups the entry by publisher domain, group and artifact id
                .body("entries.find { it.url.endsWith('" + groupId + "/" + agentId + "') }.identifier",
                        startsWith("urn:air:localhost:"))
                .body("entries.find { it.url.endsWith('" + groupId + "/" + agentId + "') }.identifier",
                        containsString(":" + groupId + ":" + agentId));
    }

    @Test
    public void testGetAiCatalogViaV3WellKnown() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String agentId = "aicat-v3-" + TestUtils.generateArtifactId().replace("-", "");

        createAgentCard(groupId, agentId, AGENT_CARD_CONTENT);

        // The same endpoint must also be exposed under the v3 well-known base URL.
        givenAtRoot()
                .when()
                .contentType(ContentType.JSON)
                .get("/apis/registry/v3/well-known/ai-catalog.json")
                .then()
                .statusCode(200)
                .body("specVersion", equalTo("1.0"))
                .body("host.displayName", equalTo("Apicurio Registry"))
                .body("entries.url", hasItem(endsWith(groupId + "/" + agentId)));
    }

    @Test
    public void testGetAiCatalogEmptyRegistryHasNoEntries() {
        // With no artifacts matching a fresh random publisher-agnostic state this just
        // verifies the document structure is always well-formed.
        givenAtRoot()
                .when()
                .contentType(ContentType.JSON)
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(200)
                .body("specVersion", equalTo("1.0"))
                .body("host", notNullValue())
                .body("entries", notNullValue());
    }

    @Test
    public void testGetAiCatalogEntryCountMatchesCreated() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String unique = TestUtils.generateArtifactId().replace("-", "");
        String agentId = "aicat-count-a-" + unique;
        String toolId = "aicat-count-t-" + unique;

        createAgentCard(groupId, agentId, AGENT_CARD_CONTENT);
        createMcpTool(groupId, toolId, MCP_TOOL_CONTENT);

        // Exactly one agent and one tool with these URLs must be present.
        givenAtRoot()
                .when()
                .contentType(ContentType.JSON)
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(200)
                .body("entries.findAll { it.url.endsWith('" + groupId + "/" + agentId + "') }",
                        hasSize(1))
                .body("entries.findAll { it.url.endsWith('" + groupId + "/" + toolId + "') }",
                        hasSize(1));
    }

    @Test
    public void testGetArdManifestMatchesAiCatalog() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String agentId = "aicat-ard-" + TestUtils.generateArtifactId().replace("-", "");
        String toolId = "aicat-ard-t-" + TestUtils.generateArtifactId().replace("-", "");

        createAgentCard(groupId, agentId, AGENT_CARD_CONTENT);
        createMcpTool(groupId, toolId, MCP_TOOL_CONTENT);

        String aiCatalogBody = givenAtRoot()
                .when()
                .contentType(ContentType.JSON)
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(200)
                .extract().asString();

        String ardBody = givenAtRoot()
                .when()
                .contentType(ContentType.JSON)
                .get("/.well-known/ard.json")
                .then()
                .statusCode(200)
                .extract().asString();

        org.junit.jupiter.api.Assertions.assertEquals(aiCatalogBody, ardBody);
    }

    private static final String AGENT_CARD_WITH_EXAMPLES_CONTENT = """
            {
                "name": "ExamplesAgent",
                "description": "An agent whose skills declare example queries",
                "version": "1.0.0",
                "supportedInterfaces": [
                    { "url": "https://example.com/agent", "protocolBinding": "http+json", "protocolVersion": "1.0" }
                ],
                "capabilities": {
                    "streaming": true
                },
                "skills": [
                    {
                        "id": "skill-one",
                        "name": "Skill One",
                        "description": "First skill",
                        "tags": ["one"],
                        "examples": ["What is the weather today?", "Forecast for tomorrow"]
                    },
                    {
                        "id": "skill-two",
                        "name": "Skill Two",
                        "description": "Second skill",
                        "tags": ["two"],
                        "examples": ["Book a flight", "Cancel my reservation", "Change seat", "Add luggage"]
                    }
                ],
                "defaultInputModes": ["text"],
                "defaultOutputModes": ["text"]
            }
            """;

    @Test
    public void testGetAiCatalogRepresentativeQueriesFromSkillExamples() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String agentId = "aicat-examples-" + TestUtils.generateArtifactId().replace("-", "");

        createAgentCard(groupId, agentId, AGENT_CARD_WITH_EXAMPLES_CONTENT);

        // Six examples exist across the two skills; output is capped at 5.
        givenAtRoot()
                .when()
                .contentType(ContentType.JSON)
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(200)
                .body("entries.find { it.url.endsWith('" + groupId + "/" + agentId + "') }.representativeQueries",
                        hasSize(5))
                .body("entries.find { it.url.endsWith('" + groupId + "/" + agentId + "') }.representativeQueries",
                        hasItem("What is the weather today?"));
    }

    @Test
    public void testGetAiCatalogNoRepresentativeQueriesWhenNoExamples() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String agentId = "aicat-noexamples-" + TestUtils.generateArtifactId().replace("-", "");
        String toolId = "aicat-noexamples-t-" + TestUtils.generateArtifactId().replace("-", "");

        createAgentCard(groupId, agentId, AGENT_CARD_CONTENT);
        createMcpTool(groupId, toolId, MCP_TOOL_CONTENT);

        givenAtRoot()
                .when()
                .contentType(ContentType.JSON)
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(200)
                .body("entries.find { it.url.endsWith('" + groupId + "/" + agentId + "') }.representativeQueries",
                        equalTo(null))
                .body("entries.find { it.url.endsWith('" + groupId + "/" + toolId + "') }.representativeQueries",
                        equalTo(null));
    }

    @Test
    public void testGetAiCatalogUpdatedAtAndTagsPopulated() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String agentId = "aicat-meta-" + TestUtils.generateArtifactId().replace("-", "");

        createAgentCard(groupId, agentId, AGENT_CARD_CONTENT);

        EditableArtifactMetaData metaData = new EditableArtifactMetaData();
        Labels labels = new Labels();
        labels.setAdditionalData(Collections.singletonMap("team", "platform"));
        metaData.setLabels(labels);
        clientV3.groups().byGroupId(groupId).artifacts().byArtifactId(agentId).put(metaData);

        givenAtRoot()
                .when()
                .contentType(ContentType.JSON)
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(200)
                .body("entries.find { it.url.endsWith('" + groupId + "/" + agentId + "') }.updatedAt",
                        notNullValue())
                .body("entries.find { it.url.endsWith('" + groupId + "/" + agentId + "') }.tags",
                        hasItem("team=platform"));
    }

    private static String skillContent(String name, String tools, String license) {
        return """
                ---
                name: %s
                description: Extract text from PDF files.
                license: %s
                allowed-tools: %s
                metadata:
                  owner: docs
                ---
                # PDF processing

                Use this skill when handling PDF files.
                """.formatted(name, license, tools);
    }

    @Test
    public void testGetAiCatalogSkillEntry() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String skillId = "aicat-skill-" + TestUtils.generateArtifactId().replace("-", "");
        String entry = "entries.find { it.identifier.endsWith(':" + groupId + ":" + skillId + "') }";

        createSkill(groupId, skillId, skillContent(skillId, "Bash(python3:*) Read", "Apache-2.0"));

        givenAtRoot()
                .when()
                .contentType(ContentType.JSON)
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(200)
                .body(entry + ".type", equalTo("application/agent-skills+md"))
                .body(entry + ".displayName", equalTo(skillId))
                .body(entry + ".description", equalTo("Extract text from PDF files."))
                // allowed-tools are permissions of the skill, not agent capabilities.
                .body(entry + ".capabilities", hasSize(0))
                .body(entry + ".tags", containsInAnyOrder("allowed-tool=Bash(python3:*)",
                        "allowed-tool=Read", "skill.license=Apache-2.0"))
                .body(entry + ".url", endsWith("groups/" + groupId + "/artifacts/" + skillId
                        + "/versions/branch=latest/content"));
    }

    @Test
    public void testGetAiCatalogIncludesMultipleSkills() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String unique = TestUtils.generateArtifactId().replace("-", "");
        String firstId = "aicat-skill-a-" + unique;
        String secondId = "aicat-skill-b-" + unique;
        String firstEntry = "entries.find { it.identifier.endsWith(':" + groupId + ":" + firstId + "') }";
        String secondEntry = "entries.find { it.identifier.endsWith(':" + groupId + ":" + secondId + "') }";

        createSkill(groupId, firstId, skillContent(firstId, "Read", "Apache-2.0"));
        createSkill(groupId, secondId, skillContent(secondId, "Write", "MIT"));

        givenAtRoot()
                .when()
                .contentType(ContentType.JSON)
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(200)
                .body("entries.findAll { it.identifier.endsWith(':" + groupId + ":" + firstId + "') }",
                        hasSize(1))
                .body("entries.findAll { it.identifier.endsWith(':" + groupId + ":" + secondId + "') }",
                        hasSize(1))
                .body(firstEntry + ".displayName", equalTo(firstId))
                .body(firstEntry + ".tags", containsInAnyOrder("allowed-tool=Read",
                        "skill.license=Apache-2.0"))
                .body(secondEntry + ".displayName", equalTo(secondId))
                .body(secondEntry + ".tags", containsInAnyOrder("allowed-tool=Write",
                        "skill.license=MIT"));
    }

    @Test
    public void testSkillEntryUsesLatestEnabledVersion() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String skillId = "aicat-skill-v-" + TestUtils.generateArtifactId().replace("-", "");
        String entry = "entries.find { it.identifier.endsWith(':" + groupId + ":" + skillId + "') }";

        createSkill(groupId, skillId, skillContent(skillId, "Read", "Apache-2.0"));
        createSkillVersion(groupId, skillId, skillContent(skillId, "Read Write", "Apache-2.0"));

        givenAtRoot()
                .when()
                .contentType(ContentType.JSON)
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(200)
                .body(entry + ".tags", containsInAnyOrder("allowed-tool=Read", "allowed-tool=Write",
                        "skill.license=Apache-2.0"));

        WrappedVersionState disabled = new WrappedVersionState();
        disabled.setState(VersionState.DISABLED);
        clientV3.groups().byGroupId(groupId).artifacts().byArtifactId(skillId).versions()
                .byVersionExpression("2").state().put(disabled);

        givenAtRoot()
                .when()
                .contentType(ContentType.JSON)
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(200)
                .body(entry + ".tags", containsInAnyOrder("allowed-tool=Read",
                        "skill.license=Apache-2.0"));
    }

    @Test
    public void testAnchoredSkillFrontmatterFallsBackToArtifactMetadata() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String skillId = "aicat-skill-anchor-" + TestUtils.generateArtifactId().replace("-", "");
        String entry = "entries.find { it.identifier.endsWith(':" + groupId + ":" + skillId + "') }";

        // The YAML parser does not resolve the alias, so the parsed tree holds the alias name
        // instead of the anchored value. A document with any anchor is discarded as a whole,
        // including its tools and license.
        String anchored = """
                ---
                name: &n anchored-name
                description: *n
                license: MIT
                allowed-tools: &t Read
                ---
                # Anchored
                """;
        // Stored directly: the REST API rejects anchored frontmatter when binding the artifact ID.
        createSkillInStorage(groupId, skillId, anchored, "Anchored Skill Artifact",
                "Artifact description");

        givenAtRoot()
                .when()
                .contentType(ContentType.JSON)
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(200)
                .body(entry + ".displayName", equalTo("Anchored Skill Artifact"))
                .body(entry + ".description", equalTo("Artifact description"))
                .body(entry + ".capabilities", hasSize(0))
                .body(entry + ".tags", nullValue());
    }

    @Test
    public void testUnparsableSkillFallsBackToArtifactMetadata() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String skillId = "aicat-skill-invalid-" + TestUtils.generateArtifactId().replace("-", "");
        String entry = "entries.find { it.identifier.endsWith(':" + groupId + ":" + skillId + "') }";

        // Stored directly: the REST API rejects SKILL content whose name cannot be resolved.
        createSkillInStorage(groupId, skillId, "# Not a SKILL.md document", "Invalid Skill Artifact",
                "Artifact description");

        givenAtRoot()
                .when()
                .contentType(ContentType.JSON)
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(200)
                .body(entry + ".displayName", equalTo("Invalid Skill Artifact"))
                .body(entry + ".description", equalTo("Artifact description"))
                .body(entry + ".capabilities", hasSize(0))
                .body(entry + ".tags", nullValue());
    }

    @Test
    public void testSkillWithoutReadableVersionFallsBackToArtifactMetadata() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String skillId = "aicat-skill-empty-" + TestUtils.generateArtifactId().replace("-", "");
        String entry = "entries.find { it.identifier.endsWith(':" + groupId + ":" + skillId + "') }";

        createSkillWithoutVersion(groupId, skillId);
        setArtifactMetadata(groupId, skillId, "Empty Skill Artifact", "Artifact description");

        givenAtRoot()
                .when()
                .contentType(ContentType.JSON)
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(200)
                .body(entry + ".displayName", equalTo("Empty Skill Artifact"))
                .body(entry + ".description", equalTo("Artifact description"))
                .body(entry + ".capabilities", hasSize(0))
                .body(entry + ".tags", nullValue());
    }

    @Test
    public void testArtifactDescriptionTakesPrecedenceOverSkillFrontmatter() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String skillId = "aicat-skill-desc-" + TestUtils.generateArtifactId().replace("-", "");
        String entry = "entries.find { it.identifier.endsWith(':" + groupId + ":" + skillId + "') }";

        createSkill(groupId, skillId, skillContent(skillId, "Read", "Apache-2.0"));
        setArtifactMetadata(groupId, skillId, null, "Artifact description");

        givenAtRoot()
                .when()
                .contentType(ContentType.JSON)
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(200)
                .body(entry + ".description", equalTo("Artifact description"));
    }

    @Test
    public void testDeprecatedLatestSkillVersionRemainsDiscoverable() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String skillId = "aicat-skill-deprecated-" + TestUtils.generateArtifactId().replace("-", "");
        String entry = "entries.find { it.identifier.endsWith(':" + groupId + ":" + skillId + "') }";

        createSkill(groupId, skillId, skillContent(skillId, "Read", "Apache-2.0"));
        createSkillVersion(groupId, skillId, skillContent(skillId, "Write", "MIT"));

        // "latest" skips only DISABLED versions, so a DEPRECATED tip is still the latest.
        WrappedVersionState deprecated = new WrappedVersionState();
        deprecated.setState(VersionState.DEPRECATED);
        clientV3.groups().byGroupId(groupId).artifacts().byArtifactId(skillId).versions()
                .byVersionExpression("2").state().put(deprecated);

        givenAtRoot()
                .when()
                .contentType(ContentType.JSON)
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(200)
                .body(entry + ".tags", containsInAnyOrder("allowed-tool=Write", "skill.license=MIT"));
    }

    @Test
    public void testDraftSkillVersionDoesNotChangeEntry() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String skillId = "aicat-skill-draft-" + TestUtils.generateArtifactId().replace("-", "");
        String entry = "entries.find { it.identifier.endsWith(':" + groupId + ":" + skillId + "') }";

        createSkill(groupId, skillId, skillContent(skillId, "Read", "Apache-2.0"));
        // A draft joins the "drafts" branch only, never "latest".
        createSkillVersion(groupId, skillId, skillContent(skillId, "Write", "MIT"), true);

        givenAtRoot()
                .when()
                .contentType(ContentType.JSON)
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(200)
                .body(entry + ".tags", containsInAnyOrder("allowed-tool=Read",
                        "skill.license=Apache-2.0"));
    }

    @Test
    public void testSkillLicenseTagDoesNotCollideWithLicenseLabel() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String skillId = "aicat-skill-license-" + TestUtils.generateArtifactId().replace("-", "");
        String entry = "entries.find { it.identifier.endsWith(':" + groupId + ":" + skillId + "') }";

        createSkill(groupId, skillId, skillContent(skillId, "Read", "Apache-2.0"));
        EditableArtifactMetaData metaData = new EditableArtifactMetaData();
        Labels labels = new Labels();
        labels.setAdditionalData(Map.of("license", "MIT"));
        metaData.setLabels(labels);
        clientV3.groups().byGroupId(groupId).artifacts().byArtifactId(skillId).put(metaData);

        givenAtRoot()
                .when()
                .contentType(ContentType.JSON)
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(200)
                .body(entry + ".tags", containsInAnyOrder("license=MIT", "allowed-tool=Read",
                        "skill.license=Apache-2.0"));
    }

    @Test
    public void testSkillEntryUrlServesStoredContent() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String skillId = "aicat-skill-url-" + TestUtils.generateArtifactId().replace("-", "");
        createSkill(groupId, skillId, skillContent(skillId, "Read Write", "Apache-2.0"));

        String url = givenAtRoot()
                .when()
                .contentType(ContentType.JSON)
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(200)
                .extract()
                .jsonPath()
                .getString("entries.find { it.identifier.endsWith(':" + groupId + ":" + skillId + "') }.url");

        String stored = new String(clientV3.groups().byGroupId(groupId).artifacts().byArtifactId(skillId)
                .versions().byVersionExpression("1").content().get().readAllBytes(), StandardCharsets.UTF_8);

        // The entry type is application/agent-skills+md, but the content endpoint serves the
        // stored SKILL.md as text/markdown.
        givenAtRoot()
                .when()
                .get(URI.create(url).getRawPath())
                .then()
                .statusCode(200)
                .contentType(ContentTypes.TEXT_MARKDOWN)
                .body(equalTo(stored));
    }

    private void createSkill(String groupId, String artifactId, String content) {
        CreateArtifact createArtifact = new CreateArtifact();
        createArtifact.setArtifactId(artifactId);
        createArtifact.setArtifactType(ArtifactType.SKILL);

        CreateVersion createVersion = new CreateVersion();
        VersionContent versionContent = new VersionContent();
        versionContent.setContent(content);
        versionContent.setContentType(ContentTypes.TEXT_MARKDOWN);
        createVersion.setContent(versionContent);
        createArtifact.setFirstVersion(createVersion);

        clientV3.groups().byGroupId(groupId).artifacts().post(createArtifact);
    }

    private void createSkillVersion(String groupId, String artifactId, String content) {
        createSkillVersion(groupId, artifactId, content, false);
    }

    private void createSkillVersion(String groupId, String artifactId, String content, boolean draft) {
        CreateVersion createVersion = new CreateVersion();
        VersionContent versionContent = new VersionContent();
        versionContent.setContent(content);
        versionContent.setContentType(ContentTypes.TEXT_MARKDOWN);
        createVersion.setContent(versionContent);
        createVersion.setIsDraft(draft);

        clientV3.groups().byGroupId(groupId).artifacts().byArtifactId(artifactId).versions()
                .post(createVersion);
    }

    private void createSkillWithoutVersion(String groupId, String artifactId) {
        CreateArtifact createArtifact = new CreateArtifact();
        createArtifact.setArtifactId(artifactId);
        createArtifact.setArtifactType(ArtifactType.SKILL);
        clientV3.groups().byGroupId(groupId).artifacts().post(createArtifact);
    }

    private void setArtifactMetadata(String groupId, String artifactId, String name, String description) {
        EditableArtifactMetaData metaData = new EditableArtifactMetaData();
        metaData.setName(name);
        metaData.setDescription(description);
        clientV3.groups().byGroupId(groupId).artifacts().byArtifactId(artifactId).put(metaData);
    }

    /**
     * Stores a SKILL artifact directly, bypassing the REST artifact-ID binding that rejects
     * content with no resolvable name or with YAML anchors.
     */
    private void createSkillInStorage(String groupId, String artifactId, String content, String name,
            String description) {
        EditableArtifactMetaDataDto artifactMetaData = EditableArtifactMetaDataDto.builder()
                .name(name)
                .description(description)
                .build();
        ContentWrapperDto versionContent = ContentWrapperDto.builder()
                .content(ContentHandle.create(content))
                .contentType(ContentTypes.TEXT_MARKDOWN)
                .references(Collections.emptyList())
                .build();
        storage.createArtifact(groupId, artifactId, ArtifactType.SKILL, artifactMetaData, "1",
                versionContent, EditableVersionMetaDataDto.builder().build(), Collections.emptyList(),
                false, false, "test-owner");
    }

    private void createAgentCard(String groupId, String artifactId, String content) {
        CreateArtifact createArtifact = new CreateArtifact();
        createArtifact.setArtifactId(artifactId);
        createArtifact.setArtifactType(ArtifactType.AGENT_CARD);

        CreateVersion createVersion = new CreateVersion();
        VersionContent versionContent = new VersionContent();
        versionContent.setContent(content);
        versionContent.setContentType(ContentTypes.APPLICATION_JSON);
        createVersion.setContent(versionContent);
        createArtifact.setFirstVersion(createVersion);

        clientV3.groups().byGroupId(groupId).artifacts().post(createArtifact);
    }

    private void createMcpTool(String groupId, String artifactId, String content) {
        CreateArtifact createArtifact = new CreateArtifact();
        createArtifact.setArtifactId(artifactId);
        createArtifact.setArtifactType(ArtifactType.MCP_TOOL);

        CreateVersion createVersion = new CreateVersion();
        VersionContent versionContent = new VersionContent();
        versionContent.setContent(content);
        versionContent.setContentType(ContentTypes.APPLICATION_JSON);
        createVersion.setContent(versionContent);
        createArtifact.setFirstVersion(createVersion);

        clientV3.groups().byGroupId(groupId).artifacts().post(createArtifact);
    }
}
