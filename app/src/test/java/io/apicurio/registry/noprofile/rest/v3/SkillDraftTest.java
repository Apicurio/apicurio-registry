package io.apicurio.registry.noprofile.rest.v3;

import io.apicurio.registry.AbstractResourceTestBase;
import io.apicurio.registry.cdi.Current;
import io.apicurio.registry.content.ContentHandle;
import io.apicurio.registry.rest.client.models.CreateArtifact;
import io.apicurio.registry.rest.client.models.CreateVersion;
import io.apicurio.registry.rest.client.models.ProblemDetails;
import io.apicurio.registry.rest.client.models.VersionContent;
import io.apicurio.registry.rest.client.models.VersionState;
import io.apicurio.registry.rest.client.models.WrappedVersionState;
import io.apicurio.registry.storage.RegistryStorage;
import io.apicurio.registry.storage.dto.ContentWrapperDto;
import io.apicurio.registry.types.ArtifactType;
import io.apicurio.registry.types.ContentTypes;
import io.apicurio.registry.utils.tests.MutabilityEnabledProfile;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;

/**
 * The SKILL artifact ID rule also applies to draft versions: when their content is updated and when they are
 * published.
 */
@QuarkusTest
@TestProfile(MutabilityEnabledProfile.class)
public class SkillDraftTest extends AbstractResourceTestBase {

    private static final String MISMATCH = "InvalidArtifactIdException: The artifact ID 'pdf-processing' must match"
            + " the name declared in the content ('pdf-tools') for artifacts of this type. Omit the artifact ID to"
            + " use the declared name.";

    @Inject
    @Current
    RegistryStorage storage;

    private static String skill(String name, String body) {
        return "---\nname: " + name + "\ndescription: Handle PDFs.\nallowed-tools: Read\n---\n" + body;
    }

    private static VersionContent content(String text, String contentType) {
        VersionContent content = new VersionContent();
        content.setContent(text);
        content.setContentType(contentType);
        return content;
    }

    /** Creates an artifact whose only version is a draft, and returns its group. */
    private String createDraft(String artifactId, String type, String text, String contentType) throws Exception {
        String groupId = "skill-drafts-" + UUID.randomUUID();
        CreateArtifact create = new CreateArtifact();
        create.setArtifactId(artifactId);
        create.setArtifactType(type);
        CreateVersion version = new CreateVersion();
        version.setVersion("1");
        version.setIsDraft(true);
        version.setContent(content(text, contentType));
        create.setFirstVersion(version);
        clientV3.groups().byGroupId(groupId).artifacts().post(create);
        return groupId;
    }

    private void publish(String groupId, String artifactId) throws Exception {
        WrappedVersionState state = new WrappedVersionState();
        state.setState(VersionState.ENABLED);
        clientV3.groups().byGroupId(groupId).artifacts().byArtifactId(artifactId).versions().byVersionExpression("1")
                .state().put(state);
    }

    private void updateContent(String groupId, String artifactId, String text, String contentType) throws Exception {
        clientV3.groups().byGroupId(groupId).artifacts().byArtifactId(artifactId).versions().byVersionExpression("1")
                .content().put(content(text, contentType));
    }

    private VersionState state(String groupId, String artifactId) throws Exception {
        return clientV3.groups().byGroupId(groupId).artifacts().byArtifactId(artifactId).versions()
                .byVersionExpression("1").get().getState();
    }

    private String storedContent(String groupId, String artifactId) throws Exception {
        return new String(clientV3.groups().byGroupId(groupId).artifacts().byArtifactId(artifactId).versions()
                .byVersionExpression("1").content().get().readAllBytes());
    }

    @Test
    public void testDraftContentUpdateToDifferentNameIsRejected() throws Exception {
        String groupId = createDraft(null, null, skill("pdf-processing", "v1\n"), ContentTypes.TEXT_MARKDOWN);

        // The generated client has no error class for a 400 on this endpoint, so check the response directly.
        given().contentType("application/json")
                .body(Map.of("content", skill("pdf-tools", "v2\n"), "contentType", ContentTypes.TEXT_MARKDOWN))
                .put("/registry/v3/groups/{groupId}/artifacts/pdf-processing/versions/1/content", groupId)
                .then().statusCode(400).body("detail", equalTo(MISMATCH));
        Assertions.assertEquals(skill("pdf-processing", "v1\n"), storedContent(groupId, "pdf-processing"));

        updateContent(groupId, "pdf-processing", skill("pdf-processing", "v2\n"), ContentTypes.TEXT_MARKDOWN);
        Assertions.assertEquals(skill("pdf-processing", "v2\n"), storedContent(groupId, "pdf-processing"));
    }

    @Test
    public void testDraftWithDifferentNameCannotBePublished() throws Exception {
        String groupId = createDraft(null, null, skill("pdf-processing", "v1\n"), ContentTypes.TEXT_MARKDOWN);
        // A draft written before the rule covered draft updates, or by another path; set through storage.
        storage.updateArtifactVersionContent(groupId, "pdf-processing", "1", ArtifactType.SKILL,
                ContentWrapperDto.builder().content(ContentHandle.create(skill("pdf-tools", "v1\n")))
                        .contentType(ContentTypes.TEXT_MARKDOWN).references(List.of()).build());

        ProblemDetails error = Assertions.assertThrows(ProblemDetails.class, () -> publish(groupId, "pdf-processing"));
        Assertions.assertEquals(400, error.getStatus());
        Assertions.assertEquals(MISMATCH, error.getDetail());
        Assertions.assertEquals(VersionState.DRAFT, state(groupId, "pdf-processing"));
    }

    @Test
    public void testDraftWithMatchingNameIsPublished() throws Exception {
        String groupId = createDraft(null, null, skill("pdf-processing", "v1\n"), ContentTypes.TEXT_MARKDOWN);
        publish(groupId, "pdf-processing");
        Assertions.assertEquals(VersionState.ENABLED, state(groupId, "pdf-processing"));
    }

    @Test
    public void testOtherTypesAreUnaffected() throws Exception {
        String tool = "{\"name\": \"%s\", \"description\": \"d\", \"inputSchema\": {\"type\": \"object\"}}";
        String groupId = createDraft("my-tool", ArtifactType.MCP_TOOL, tool.formatted("tool-a"),
                ContentTypes.APPLICATION_JSON);
        updateContent(groupId, "my-tool", tool.formatted("tool-b"), ContentTypes.APPLICATION_JSON);
        publish(groupId, "my-tool");
        Assertions.assertEquals(VersionState.ENABLED, state(groupId, "my-tool"));
        Assertions.assertEquals(tool.formatted("tool-b"), storedContent(groupId, "my-tool"));
    }
}
