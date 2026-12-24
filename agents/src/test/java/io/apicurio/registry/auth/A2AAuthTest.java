package io.apicurio.registry.auth;

import io.apicurio.registry.AbstractResourceTestBase;
import io.apicurio.registry.client.RegistryClientFactory;
import io.apicurio.registry.rest.client.RegistryClient;
import io.apicurio.registry.rest.client.models.CreateArtifact;
import io.apicurio.registry.rest.client.models.CreateVersion;
import io.apicurio.registry.rest.client.models.EditableArtifactMetaData;
import io.apicurio.registry.rest.client.models.Labels;
import io.apicurio.registry.rest.client.models.VersionContent;
import io.apicurio.registry.types.ArtifactType;
import io.apicurio.registry.types.ContentTypes;
import io.apicurio.registry.utils.tests.ApicurioTestTags;
import io.apicurio.registry.utils.tests.TestUtils;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import io.vertx.core.Vertx;
import org.eclipse.microprofile.config.ConfigProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for A2A agent visibility and entitlement filtering with authentication enabled.
 */
@QuarkusTest
@TestProfile(A2AAuthTestProfile.class)
@Tag(ApicurioTestTags.SLOW)
public class A2AAuthTest extends AbstractResourceTestBase {

    private static final String ADMIN_USERNAME = "alice";
    private static final String ADMIN_PASSWORD = "alice";
    private static final String DEVELOPER_USERNAME = "bob1";
    private static final String DEVELOPER_PASSWORD = "bob1";
    private static final String READONLY_USERNAME = "duncan";
    private static final String READONLY_PASSWORD = "duncan";
    private static final String NO_ROLE_USERNAME = "eve";
    private static final String NO_ROLE_PASSWORD = "eve";

    private static final String AGENT_CARD_CONTENT = """
            {
                "name": "TestAgent",
                "description": "A test AI agent",
                "version": "1.0.0",
                "supportedInterfaces": [
                    { "url": "https://example.com/agent", "protocolBinding": "http+json", "protocolVersion": "1.0" }
                ],
                "capabilities": { "streaming": false, "pushNotifications": false },
                "skills": [
                    { "id": "test-skill", "name": "Test Skill", "description": "A test skill", "tags": ["testing"] }
                ],
                "defaultInputModes": ["text"],
                "defaultOutputModes": ["text"]
            }
            """;

    private String serverRootUrl;

    @Override
    protected RegistryClient createRestClientV3(Vertx vertx) {
        return RegistryClientFactory.create(boundedClientOptions(registryV3ApiUrl, vertx)
                .basicAuth(ADMIN_USERNAME, ADMIN_PASSWORD));
    }

    @BeforeEach
    public void setUpA2AAuth() {
        int port = ConfigProvider.getConfig().getValue("quarkus.http.test-port", Integer.class);
        serverRootUrl = "http://localhost:" + port;
    }

    private RequestSpecification givenAtRoot() {
        return RestAssured.given().baseUri(serverRootUrl);
    }

    private RequestSpecification givenAsAdmin() {
        return givenAtRoot().auth().preemptive().basic(ADMIN_USERNAME, ADMIN_PASSWORD);
    }

    private RequestSpecification givenAsDeveloper() {
        return givenAtRoot().auth().preemptive().basic(DEVELOPER_USERNAME, DEVELOPER_PASSWORD);
    }

    private RequestSpecification givenAsReadonly() {
        return givenAtRoot().auth().preemptive().basic(READONLY_USERNAME, READONLY_PASSWORD);
    }

    private RegistryClient adminClient() {
        return RegistryClientFactory.create(boundedClientOptions(registryV3ApiUrl, vertx)
                .basicAuth(ADMIN_USERNAME, ADMIN_PASSWORD));
    }

    private RegistryClient developerClient() {
        return RegistryClientFactory.create(boundedClientOptions(registryV3ApiUrl, vertx)
                .basicAuth(DEVELOPER_USERNAME, DEVELOPER_PASSWORD));
    }

    // --- Public endpoint works without authentication ---

    @Test
    public void testPublicEndpointNoAuthRequired() {
        givenAtRoot()
                .when()
                .get("/.well-known/agents")
                .then()
                .statusCode(200)
                .body("count", notNullValue())
                .body("agents", notNullValue());
    }

    // --- Private visibility: only owner and admin can see ---

    @Test
    public void testPrivateAgentVisibleOnlyToOwnerAndAdmin() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String artifactId = "private-agent-auth-test";

        // Developer creates an agent card
        createAgentCard(developerClient(), groupId, artifactId, AGENT_CARD_CONTENT);
        setVisibility(adminClient(), groupId, artifactId, "private");

        // Developer (owner) can see it via the agents endpoint
        givenAsDeveloper()
                .when()
                .get("/.well-known/agents")
                .then()
                .statusCode(200)
                .body("agents.artifactId", hasItem(artifactId));

        // Admin can see it via the agents endpoint
        givenAsAdmin()
                .when()
                .get("/.well-known/agents")
                .then()
                .statusCode(200)
                .body("agents.artifactId", hasItem(artifactId));

        // Readonly user (not owner, not admin) cannot see it
        givenAsReadonly()
                .when()
                .get("/.well-known/agents")
                .then()
                .statusCode(200)
                .body("agents.artifactId", not(hasItem(artifactId)));
    }

    // --- Public visibility: visible to everyone ---

    @Test
    public void testPublicAgentVisibleToEveryone() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String artifactId = "public-agent-auth-test";

        createAgentCard(adminClient(), groupId, artifactId, AGENT_CARD_CONTENT);
        setVisibility(adminClient(), groupId, artifactId, "public");

        // Unauthenticated can see it via the agents endpoint
        givenAtRoot()
                .when()
                .get("/.well-known/agents")
                .then()
                .statusCode(200)
                .body("agents.artifactId", hasItem(artifactId));

        // Authenticated users can also see it via the agents endpoint
        givenAsReadonly()
                .when()
                .get("/.well-known/agents")
                .then()
                .statusCode(200)
                .body("agents.artifactId", hasItem(artifactId));
    }

    // --- Entitled (default) visibility: visible to any authenticated user ---

    @Test
    public void testEntitledAgentVisibleToAuthenticatedUsers() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String artifactId = "entitled-agent-auth-test";

        createAgentCard(adminClient(), groupId, artifactId, AGENT_CARD_CONTENT);
        // No explicit visibility label set — defaults to "entitled"

        // Authenticated readonly user can see it
        givenAsReadonly()
                .when()
                .get("/.well-known/agents")
                .then()
                .statusCode(200)
                .body("agents.artifactId", hasItem(artifactId));

        // Not visible to an unauthenticated caller (no public label)
        givenAtRoot()
                .when()
                .get("/.well-known/agents")
                .then()
                .statusCode(200)
                .body("agents.artifactId", not(hasItem(artifactId)));
    }

    @Test
    public void testEntitledAgentHiddenFromUserWithoutReadAccess() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String artifactId = "entitled-agent-no-role-test";
        createAgentCard(adminClient(), groupId, artifactId, AGENT_CARD_CONTENT);

        // The user without a registry role cannot read the card through the regular API...
        givenAtRoot().auth().preemptive().basic(NO_ROLE_USERNAME, NO_ROLE_PASSWORD)
                .when()
                .get("/apis/registry/v3/groups/" + groupId + "/artifacts/" + artifactId)
                .then()
                .statusCode(403);

        // ...so discovery must not reveal it either: "entitled" means entitled to read it.
        givenAtRoot().auth().preemptive().basic(NO_ROLE_USERNAME, NO_ROLE_PASSWORD)
                .when()
                .get("/.well-known/agents")
                .then()
                .statusCode(200)
                .body("agents.artifactId", not(hasItem(artifactId)));

        // A public card stays discoverable by everyone, including this user.
        setVisibility(adminClient(), groupId, artifactId, "public");
        givenAtRoot().auth().preemptive().basic(NO_ROLE_USERNAME, NO_ROLE_PASSWORD)
                .when()
                .get("/.well-known/agents")
                .then()
                .statusCode(200)
                .body("agents.artifactId", hasItem(artifactId));
    }

    // --- Admin can see private agents owned by other users ---

    @Test
    public void testAdminCanSeePrivateAgentOwnedByOtherUser() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String artifactId = "other-user-private-agent";

        // Developer creates a private agent
        createAgentCard(developerClient(), groupId, artifactId, AGENT_CARD_CONTENT);
        setVisibility(adminClient(), groupId, artifactId, "private");

        // Admin (not the owner) can still see it
        givenAsAdmin()
                .when()
                .get("/.well-known/agents")
                .then()
                .statusCode(200)
                .body("agents.artifactId", hasItem(artifactId));

        // Readonly user (not owner, not admin) cannot see it
        givenAsReadonly()
                .when()
                .get("/.well-known/agents")
                .then()
                .statusCode(200)
                .body("agents.artifactId", not(hasItem(artifactId)));
    }

    // --- Default visibility fallback ---

    @Test
    public void testDefaultVisibilityFallback() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String artifactId = "no-label-agent";

        // Create agent without visibility label
        createAgentCard(adminClient(), groupId, artifactId, AGENT_CARD_CONTENT);

        // Should be visible to authenticated users (default = "entitled")
        givenAsReadonly()
                .when()
                .get("/.well-known/agents")
                .then()
                .statusCode(200)
                .body("agents.artifactId", hasItem(artifactId));

        // Should NOT be visible to an unauthenticated caller
        givenAtRoot()
                .when()
                .get("/.well-known/agents")
                .then()
                .statusCode(200)
                .body("agents.artifactId", not(hasItem(artifactId)));
    }

    // --- Search respects visibility ---

    @Test
    public void testSearchRespectsPrivateVisibility() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String artifactId = "private-search-test";

        createAgentCard(developerClient(), groupId, artifactId, AGENT_CARD_CONTENT);
        setVisibility(adminClient(), groupId, artifactId, "private");

        // Readonly user cannot see private agent via search
        givenAsReadonly()
                .when()
                .get("/.well-known/agents")
                .then()
                .statusCode(200)
                .body("agents.artifactId", not(hasItem(artifactId)));

        // Developer (owner) can see it via search
        givenAsDeveloper()
                .when()
                .get("/.well-known/agents")
                .then()
                .statusCode(200)
                .body("agents.artifactId", hasItem(artifactId));
    }

    // --- SKILL artifacts use the same visibility filter ---

    @Test
    public void testPrivateSkillFilteredFromAiCatalogAndArd() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String unique = TestUtils.generateArtifactId().replace("-", "");
        String privateSkillId = "private-skill-" + unique;
        String publicSkillId = "public-skill-" + unique;
        String entitledSkillId = "entitled-skill-" + unique;

        createSkill(developerClient(), groupId, privateSkillId);
        setVisibility(adminClient(), groupId, privateSkillId, "private");
        createSkill(adminClient(), groupId, publicSkillId);
        setVisibility(adminClient(), groupId, publicSkillId, "public");
        // No visibility label: the configured default, "entitled", applies.
        createSkill(adminClient(), groupId, entitledSkillId);

        // The owner sees the private and public skills in the AI Catalog.
        givenAsDeveloper()
                .when()
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(200)
                .body("entries.identifier", hasItems(
                        containsString(":" + groupId + ":" + privateSkillId),
                        containsString(":" + groupId + ":" + publicSkillId)));

        // A reader who is neither owner nor admin sees only the public skill.
        givenAsReadonly()
                .when()
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(200)
                .body("entries.identifier", hasItem(containsString(":" + groupId + ":" + publicSkillId)))
                .body("entries.identifier", hasItem(containsString(":" + groupId + ":" + entitledSkillId)))
                .body("entries.identifier", not(hasItem(containsString(":" + groupId + ":" + privateSkillId))));

        // Admin sees the private skill too.
        givenAsAdmin()
                .when()
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(200)
                .body("entries.identifier", hasItem(containsString(":" + groupId + ":" + privateSkillId)));

        // The ARD browse endpoint uses the same candidates.
        givenAsReadonly()
                .queryParam("filter", "type=application/agent-skills+md")
                .queryParam("pageSize", 500)
                .when()
                .get("/.well-known/ard/agents")
                .then()
                .statusCode(200)
                .body("items.identifier", hasItem(containsString(":" + groupId + ":" + publicSkillId)))
                .body("items.identifier",
                        hasItem(containsString(":" + groupId + ":" + entitledSkillId)))
                .body("items.identifier", not(hasItem(containsString(":" + groupId + ":" + privateSkillId))));

        // ARD search applies the same visibility filter.
        List<String> developerResults = ardSearch(givenAsDeveloper(), unique);
        assertEquals(3, developerResults.size());
        assertTrue(developerResults.stream()
                .anyMatch(id -> id.contains(":" + groupId + ":" + privateSkillId)));
        assertTrue(developerResults.stream()
                .anyMatch(id -> id.contains(":" + groupId + ":" + publicSkillId)));
        assertTrue(developerResults.stream()
                .anyMatch(id -> id.contains(":" + groupId + ":" + entitledSkillId)));

        List<String> readonlyResults = ardSearch(givenAsReadonly(), unique);
        assertEquals(2, readonlyResults.size());
        assertTrue(readonlyResults.stream()
                .anyMatch(id -> id.contains(":" + groupId + ":" + publicSkillId)));
        assertTrue(readonlyResults.stream()
                .anyMatch(id -> id.contains(":" + groupId + ":" + entitledSkillId)));
        assertFalse(readonlyResults.stream()
                .anyMatch(id -> id.contains(":" + groupId + ":" + privateSkillId)));
    }

    @Test
    public void testSkillContentUrlIsProtectedByArtifactReadAccess() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String artifactId = "skill-content-auth-test";
        createSkill(adminClient(), groupId, artifactId);

        String path = "/apis/registry/v3/groups/" + groupId + "/artifacts/" + artifactId
                + "/versions/branch=latest/content";
        String stored = new String(adminClient().groups().byGroupId(groupId).artifacts()
                .byArtifactId(artifactId).versions().byVersionExpression("1").content().get()
                .readAllBytes(), StandardCharsets.UTF_8);

        // A reader with Read access gets the exact stored body.
        givenAsReadonly().when().get(path).then().statusCode(200).body(equalTo(stored));

        // A user without any registry role has no Read access, so the content is denied.
        givenAtRoot().auth().preemptive().basic(NO_ROLE_USERNAME, NO_ROLE_PASSWORD)
                .when().get(path).then().statusCode(403);

        // Visibility filters discovery, it does not guard the content URL: a public skill
        // stays unreadable for a user without Read permission.
        setVisibility(adminClient(), groupId, artifactId, "public");
        givenAtRoot().auth().preemptive().basic(NO_ROLE_USERNAME, NO_ROLE_PASSWORD)
                .when().get(path).then().statusCode(403);
    }

    @Test
    public void testEntitledSkillHiddenFromUserWithoutReadAccess() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String artifactId = "entitled-skill-no-role-test";
        createSkill(adminClient(), groupId, artifactId);

        // The user without a registry role cannot read the skill through the regular API...
        givenAtRoot().auth().preemptive().basic(NO_ROLE_USERNAME, NO_ROLE_PASSWORD)
                .when()
                .get("/apis/registry/v3/groups/" + groupId + "/artifacts/" + artifactId)
                .then()
                .statusCode(403);

        // ...and the AI Catalog and ARD endpoints themselves require Read access, so they
        // reject that user rather than list the entitled skill. The shared visibility filter's
        // no-read case is covered directly by AgentVisibilityFilterTest.
        givenAtRoot().auth().preemptive().basic(NO_ROLE_USERNAME, NO_ROLE_PASSWORD)
                .when()
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(403);
        givenAtRoot().auth().preemptive().basic(NO_ROLE_USERNAME, NO_ROLE_PASSWORD)
                .when()
                .contentType(ContentType.JSON)
                .body("{\"query\": {\"text\": \"" + artifactId + "\"}}")
                .post("/.well-known/ard/search")
                .then()
                .statusCode(403);

        // A reader with Read access sees the entitled skill.
        givenAsReadonly()
                .when()
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(200)
                .body("entries.identifier", hasItem(containsString(":" + groupId + ":" + artifactId)));
    }

    private List<String> ardSearch(RequestSpecification spec, String text) {
        return spec.contentType(ContentType.JSON)
                .body("{\"query\": {\"text\": \"" + text + "\"}}")
                .post("/.well-known/ard/search")
                .then()
                .statusCode(200)
                .extract()
                .jsonPath()
                .getList("results.identifier", String.class);
    }

    private void createSkill(RegistryClient client, String groupId, String artifactId) {
        String content = "---\nname: " + artifactId
                + "\ndescription: A skill used by visibility tests.\nallowed-tools: Read\n---\n# Skill\n";

        CreateArtifact createArtifact = new CreateArtifact();
        createArtifact.setArtifactId(artifactId);
        createArtifact.setArtifactType(ArtifactType.SKILL);

        CreateVersion createVersion = new CreateVersion();
        VersionContent versionContent = new VersionContent();
        versionContent.setContent(content);
        versionContent.setContentType(ContentTypes.TEXT_MARKDOWN);
        createVersion.setContent(versionContent);
        createArtifact.setFirstVersion(createVersion);

        client.groups().byGroupId(groupId).artifacts().post(createArtifact);
    }

    // --- Helpers ---

    private void createAgentCard(RegistryClient client, String groupId, String artifactId,
            String content) {
        CreateArtifact createArtifact = new CreateArtifact();
        createArtifact.setArtifactId(artifactId);
        createArtifact.setArtifactType(ArtifactType.AGENT_CARD);

        CreateVersion createVersion = new CreateVersion();
        VersionContent versionContent = new VersionContent();
        versionContent.setContent(content);
        versionContent.setContentType(ContentTypes.APPLICATION_JSON);
        createVersion.setContent(versionContent);
        createArtifact.setFirstVersion(createVersion);

        client.groups().byGroupId(groupId).artifacts().post(createArtifact);
    }

    private void setVisibility(RegistryClient client, String groupId, String artifactId,
            String visibility) {
        EditableArtifactMetaData meta = new EditableArtifactMetaData();
        Labels labels = new Labels();
        labels.setAdditionalData(Map.of("apicurio.agent.visibility", visibility));
        meta.setLabels(labels);
        client.groups().byGroupId(groupId).artifacts().byArtifactId(artifactId).put(meta);
    }
}
