package io.apicurio.registry.agents.services;

import io.apicurio.registry.AbstractResourceTestBase;
import io.apicurio.registry.rest.client.models.CreateArtifact;
import io.apicurio.registry.rest.client.models.CreateArtifactResponse;
import io.apicurio.registry.rest.client.models.CreateRule;
import io.apicurio.registry.rest.client.models.CreateVersion;
import io.apicurio.registry.rest.client.models.RuleType;
import io.apicurio.registry.rest.client.models.VersionContent;
import io.apicurio.registry.types.ArtifactType;
import io.apicurio.registry.types.ContentTypes;
import io.apicurio.registry.utils.tests.TestUtils;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies that {@code MODEL_SCHEMA} remains fully functional through 3.x while emitting its one-time
 * deprecation warning on writes, and that non-deprecated types do not trigger the warning.
 */
@QuarkusTest
@SuppressWarnings("deprecation")
public class ModelSchemaDeprecationTest extends AbstractResourceTestBase {

    private static final String VALID_MODEL_SCHEMA_V1 = """
            {
              "modelId": "sentiment-classifier",
              "provider": "acme",
              "version": "1.0.0",
              "input": {
                "type": "object",
                "properties": {
                  "text": { "type": "string" }
                },
                "required": ["text"]
              },
              "output": {
                "type": "object",
                "properties": {
                  "label": { "type": "string" }
                }
              }
            }
            """;

    private static final String VALID_MODEL_SCHEMA_V2 = """
            {
              "modelId": "sentiment-classifier",
              "provider": "acme",
              "version": "1.1.0",
              "input": {
                "type": "object",
                "properties": {
                  "text": { "type": "string" },
                  "locale": { "type": "string" }
                },
                "required": ["text"]
              },
              "output": {
                "type": "object",
                "properties": {
                  "label": { "type": "string" },
                  "score": { "type": "number" }
                }
              }
            }
            """;

    @Inject
    ModelSchemaDeprecationWriteHook deprecationWriteHook;

    @BeforeEach
    void resetDeprecationFlag() {
        deprecationWriteHook.resetForTesting();
    }

    @Test
    void modelSchemaRemainsFunctionalAndEmitsDeprecationWarning() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String jsonId = "plain-json-" + TestUtils.generateArtifactId();
        String modelId = "deprecated-model-" + TestUtils.generateArtifactId();

        // Creating a non-deprecated artifact must not trigger the MODEL_SCHEMA deprecation warning.
        CreateArtifact jsonRequest = createRequest(jsonId, ArtifactType.JSON, "{\"type\":\"object\"}");
        clientV3.groups().byGroupId(groupId).artifacts().post(jsonRequest);
        assertFalse(deprecationWriteHook.hasWarned(),
                "Creating a JSON artifact must not emit the MODEL_SCHEMA deprecation warning");

        // Creating a MODEL_SCHEMA artifact still succeeds and emits the deprecation warning.
        CreateArtifact modelRequest = createRequest(modelId, ArtifactType.MODEL_SCHEMA, VALID_MODEL_SCHEMA_V1);
        CreateArtifactResponse created = clientV3.groups().byGroupId(groupId).artifacts().post(modelRequest);
        assertEquals(ArtifactType.MODEL_SCHEMA, created.getArtifact().getArtifactType());
        assertEquals("1", created.getVersion().getVersion());
        assertTrue(deprecationWriteHook.hasWarned(),
                "Creating a MODEL_SCHEMA artifact must emit the deprecation warning");

        // Validity rules and new versions continue to work unchanged.
        CreateRule validityRule = new CreateRule();
        validityRule.setRuleType(RuleType.VALIDITY);
        validityRule.setConfig("FULL");
        clientV3.groups().byGroupId(groupId).artifacts().byArtifactId(modelId).rules().post(validityRule);

        CreateVersion v2 = new CreateVersion();
        VersionContent v2Content = new VersionContent();
        v2Content.setContent(VALID_MODEL_SCHEMA_V2);
        v2Content.setContentType(ContentTypes.APPLICATION_JSON);
        v2.setContent(v2Content);
        var createdV2 = clientV3.groups().byGroupId(groupId).artifacts().byArtifactId(modelId).versions().post(v2);
        assertEquals("2", createdV2.getVersion());

        // Reading and searching existing MODEL_SCHEMA artifacts continues to work unchanged.
        byte[] content = clientV3.groups().byGroupId(groupId).artifacts().byArtifactId(modelId).versions()
                .byVersionExpression("2").content().get().readAllBytes();
        assertTrue(new String(content, StandardCharsets.UTF_8).contains("\"1.1.0\""));

        var search = clientV3.search().artifacts().get(cfg -> {
            cfg.queryParameters.groupId = groupId;
            cfg.queryParameters.artifactType = ArtifactType.MODEL_SCHEMA;
        });
        assertEquals(1, search.getCount());
        assertEquals(modelId, search.getArtifacts().get(0).getArtifactId());
    }

    private static CreateArtifact createRequest(String artifactId, String artifactType, String content) {
        VersionContent vc = new VersionContent();
        vc.setContent(content);
        vc.setContentType(ContentTypes.APPLICATION_JSON);
        CreateVersion firstVersion = new CreateVersion();
        firstVersion.setContent(vc);
        CreateArtifact req = new CreateArtifact();
        req.setArtifactId(artifactId);
        req.setArtifactType(artifactType);
        req.setFirstVersion(firstVersion);
        return req;
    }
}
