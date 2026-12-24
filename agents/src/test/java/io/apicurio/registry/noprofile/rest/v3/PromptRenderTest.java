/*
 * Copyright 2024 Red Hat
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.apicurio.registry.noprofile.rest.v3;

import io.apicurio.registry.AbstractResourceTestBase;
import io.apicurio.registry.rest.client.models.ProblemDetails;
import io.apicurio.registry.rest.client.models.RenderPromptRequest;
import io.apicurio.registry.rest.client.models.RenderPromptRequestVariables;
import io.apicurio.registry.rest.client.models.VersionMetaData;
import io.apicurio.registry.rest.client.models.VersionState;
import io.apicurio.registry.rest.client.models.WrappedVersionState;
import io.apicurio.registry.types.ArtifactType;
import io.apicurio.registry.types.ContentTypes;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Integration tests for the prompt template rendering endpoint.
 * POST /groups/{groupId}/artifacts/{artifactId}/versions/{version}/render
 *
 * Note: Detailed validation logic tests are in PromptRenderingServiceTest.
 * These tests focus on API contract, response format, and error handling.
 */
@QuarkusTest
public class PromptRenderTest extends AbstractResourceTestBase {

    private static final String PROMPT_TEMPLATE = "PROMPT_TEMPLATE";

    /**
     * Creates a simple prompt template content.
     */
    private String createPromptContent(String template) {
        return String.format("""
            {
              "templateId": "test-prompt",
              "name": "Test Prompt",
              "template": "%s"
            }
            """, template.replace("\"", "\\\""));
    }

    /**
     * Creates a prompt template with variable schema.
     */
    private String createPromptWithSchema(String template, String variablesJson) {
        return String.format("""
            {
              "templateId": "test-prompt",
              "name": "Test Prompt",
              "template": "%s",
              "variables": %s
            }
            """, template.replace("\"", "\\\""), variablesJson);
    }

    @Test
    public void testBasicRender() throws Exception {
        String group = "render-test-" + UUID.randomUUID().toString();
        String artifactId = "greeting-prompt";

        String content = createPromptContent("Hello, {{name}}! Welcome to {{place}}.");

        createArtifact(group, artifactId, PROMPT_TEMPLATE, content, ContentTypes.APPLICATION_JSON);

        Map<String, Object> request = new HashMap<>();
        Map<String, Object> variables = new HashMap<>();
        variables.put("name", "Alice");
        variables.put("place", "Wonderland");
        request.put("variables", variables);

        given().when()
                .contentType(CT_JSON)
                .pathParam("groupId", group)
                .pathParam("artifactId", artifactId)
                .pathParam("versionExpression", "branch=latest")
                .body(request)
                .post("/registry/v3/groups/{groupId}/artifacts/{artifactId}/versions/{versionExpression}/render")
                .then()
                .statusCode(200)
                .body("rendered", equalTo("Hello, Alice! Welcome to Wonderland."))
                .body("groupId", equalTo(group))
                .body("artifactId", equalTo(artifactId))
                .body("version", notNullValue())
                .body("validationErrors", hasSize(0));
    }

    @Test
    public void testRenderWithVersionNumber() throws Exception {
        String group = "version-render-" + UUID.randomUUID().toString();
        String artifactId = "versioned-prompt";

        String content = createPromptContent("Message: {{message}}");

        var response = createArtifact(group, artifactId, PROMPT_TEMPLATE, content, ContentTypes.APPLICATION_JSON);
        String version = response.getVersion().getVersion();

        Map<String, Object> request = Map.of(
                "variables", Map.of("message", "Hello World")
        );

        given().when()
                .contentType(CT_JSON)
                .pathParam("groupId", group)
                .pathParam("artifactId", artifactId)
                .pathParam("versionExpression", version)
                .body(request)
                .post("/registry/v3/groups/{groupId}/artifacts/{artifactId}/versions/{versionExpression}/render")
                .then()
                .statusCode(200)
                .body("rendered", equalTo("Message: Hello World"))
                .body("version", equalTo(version));
    }

    @Test
    public void testRenderValidationErrorResponseFormat() throws Exception {
        String group = "validation-format-" + UUID.randomUUID().toString();
        String artifactId = "validated-prompt";

        String variablesSchema = """
            {
              "name": { "type": "string", "required": true },
              "count": { "type": "integer", "minimum": 1 }
            }
            """;

        String content = createPromptWithSchema("Hello {{name}}, count: {{count}}", variablesSchema);

        createArtifact(group, artifactId, PROMPT_TEMPLATE, content, ContentTypes.APPLICATION_JSON);

        // Missing required 'name' and 'count' below minimum
        Map<String, Object> request = Map.of(
                "variables", Map.of("count", 0)
        );

        // Verify the API returns validation errors in the expected format
        given().when()
                .contentType(CT_JSON)
                .pathParam("groupId", group)
                .pathParam("artifactId", artifactId)
                .pathParam("versionExpression", "branch=latest")
                .body(request)
                .post("/registry/v3/groups/{groupId}/artifacts/{artifactId}/versions/{versionExpression}/render")
                .then()
                .statusCode(200)
                .body("validationErrors", hasSize(2))
                .body("validationErrors[0].variableName", notNullValue())
                .body("validationErrors[0].message", notNullValue());
    }

    @Test
    public void testRenderWholeNumberDecimalSuppliedForIntegerVariable() throws Exception {
        String group = "integer-decimal-" + UUID.randomUUID().toString();
        String artifactId = "limit-prompt";

        String variablesSchema = """
            {
              "max_results": { "type": "integer" }
            }
            """;

        String content = createPromptWithSchema("Limit: {{max_results}}", variablesSchema);

        createArtifact(group, artifactId, PROMPT_TEMPLATE, content, ContentTypes.APPLICATION_JSON);

        // A JSON client commonly serializes a whole number with a decimal point; the request body
        // is parsed into a Double before it reaches the integer coercion/validation.
        String requestBody = """
            {
              "variables": { "max_results": 7.0 }
            }
            """;

        given().when()
                .contentType(CT_JSON)
                .pathParam("groupId", group)
                .pathParam("artifactId", artifactId)
                .pathParam("versionExpression", "branch=latest")
                .body(requestBody)
                .post("/registry/v3/groups/{groupId}/artifacts/{artifactId}/versions/{versionExpression}/render")
                .then()
                .statusCode(200)
                .body("rendered", equalTo("Limit: 7"))
                .body("validationErrors", hasSize(0));
    }

    @Test
    public void testRenderFractionalValueRejectedForIntegerVariable() throws Exception {
        String group = "integer-fraction-" + UUID.randomUUID().toString();
        String artifactId = "limit-prompt";

        String variablesSchema = """
            {
              "max_results": { "type": "integer" }
            }
            """;

        String content = createPromptWithSchema("Limit: {{max_results}}", variablesSchema);

        createArtifact(group, artifactId, PROMPT_TEMPLATE, content, ContentTypes.APPLICATION_JSON);

        String requestBody = """
            {
              "variables": { "max_results": 7.5 }
            }
            """;

        given().when()
                .contentType(CT_JSON)
                .pathParam("groupId", group)
                .pathParam("artifactId", artifactId)
                .pathParam("versionExpression", "branch=latest")
                .body(requestBody)
                .post("/registry/v3/groups/{groupId}/artifacts/{artifactId}/versions/{versionExpression}/render")
                .then()
                .statusCode(200)
                .body("validationErrors", hasSize(1))
                .body("validationErrors[0].variableName", equalTo("max_results"))
                .body("validationErrors[0].expectedType", equalTo("integer"));
    }

    @Test
    public void testRenderYamlTemplate() throws Exception {
        String group = "yaml-render-" + UUID.randomUUID().toString();
        String artifactId = "yaml-prompt";

        String yamlContent = """
            templateId: yaml-test
            name: YAML Prompt
            template: "Hello {{name}}, your task is {{task}}."
            variables:
              name:
                type: string
              task:
                type: string
            """;

        createArtifact(group, artifactId, PROMPT_TEMPLATE, yamlContent, ContentTypes.APPLICATION_YAML);

        Map<String, Object> request = Map.of(
                "variables", Map.of(
                        "name", "Developer",
                        "task", "testing"
                )
        );

        given().when()
                .contentType(CT_JSON)
                .pathParam("groupId", group)
                .pathParam("artifactId", artifactId)
                .pathParam("versionExpression", "branch=latest")
                .body(request)
                .post("/registry/v3/groups/{groupId}/artifacts/{artifactId}/versions/{versionExpression}/render")
                .then()
                .statusCode(200)
                .body("rendered", equalTo("Hello Developer, your task is testing."));
    }

    @Test
    public void testRenderNonPromptTemplateArtifact() throws Exception {
        String group = "wrong-type-" + UUID.randomUUID().toString();
        String artifactId = "openapi-artifact";

        String openApiContent = resourceToString("openapi-empty.json");

        // Create an OpenAPI artifact (not a PROMPT_TEMPLATE)
        createArtifact(group, artifactId, "OPENAPI", openApiContent, ContentTypes.APPLICATION_JSON);

        Map<String, Object> request = Map.of(
                "variables", Map.of("name", "test")
        );

        // Should fail because artifact type is not PROMPT_TEMPLATE
        given().when()
                .contentType(CT_JSON)
                .pathParam("groupId", group)
                .pathParam("artifactId", artifactId)
                .pathParam("versionExpression", "branch=latest")
                .body(request)
                .post("/registry/v3/groups/{groupId}/artifacts/{artifactId}/versions/{versionExpression}/render")
                .then()
                .statusCode(400);
    }

    @Test
    public void testRenderNonExistentArtifact() throws Exception {
        String group = "nonexistent-" + UUID.randomUUID().toString();
        String artifactId = "does-not-exist";

        Map<String, Object> request = Map.of(
                "variables", Map.of("name", "test")
        );

        given().when()
                .contentType(CT_JSON)
                .pathParam("groupId", group)
                .pathParam("artifactId", artifactId)
                .pathParam("versionExpression", "branch=latest")
                .body(request)
                .post("/registry/v3/groups/{groupId}/artifacts/{artifactId}/versions/{versionExpression}/render")
                .then()
                .statusCode(404);
    }

    @Test
    public void testRenderTemplateMissingTemplateField() throws Exception {
        String group = "missing-template-field-" + UUID.randomUUID().toString();
        String artifactId = "no-template-field";

        // Valid JSON, but not a usable prompt template. Content is only validated on creation when a
        // VALIDITY rule is enabled, so this is storable.
        String content = """
            {
              "templateId": "no-template",
              "name": "No Template"
            }
            """;

        createArtifact(group, artifactId, PROMPT_TEMPLATE, content, ContentTypes.APPLICATION_JSON);

        Map<String, Object> request = Map.of(
                "variables", Map.of("name", "test")
        );

        // Bad stored content is a client error, not a 500 (a 500 would be reported to the liveness check).
        given().when()
                .contentType(CT_JSON)
                .pathParam("groupId", group)
                .pathParam("artifactId", artifactId)
                .pathParam("versionExpression", "branch=latest")
                .body(request)
                .post("/registry/v3/groups/{groupId}/artifacts/{artifactId}/versions/{versionExpression}/render")
                .then()
                .statusCode(400);
    }

    @Test
    public void testRenderTemplateWithUnparseableContent() throws Exception {
        String group = "unparseable-template-" + UUID.randomUUID().toString();
        String artifactId = "unparseable-content";

        String content = "{{{{not valid yaml or json}}}}";

        createArtifact(group, artifactId, PROMPT_TEMPLATE, content, ContentTypes.APPLICATION_JSON);

        Map<String, Object> request = Map.of(
                "variables", Map.of()
        );

        given().when()
                .contentType(CT_JSON)
                .pathParam("groupId", group)
                .pathParam("artifactId", artifactId)
                .pathParam("versionExpression", "branch=latest")
                .body(request)
                .post("/registry/v3/groups/{groupId}/artifacts/{artifactId}/versions/{versionExpression}/render")
                .then()
                .statusCode(400);
    }

    @Test
    public void testRenderTemplateWithEmptyDocumentContent() throws Exception {
        String group = "empty-document-" + UUID.randomUUID().toString();
        String artifactId = "comment-only-content";

        // A YAML comment parses to an empty document (null node), which must be a 400, not a 500.
        String content = "# just a comment";

        createArtifact(group, artifactId, PROMPT_TEMPLATE, content, ContentTypes.APPLICATION_JSON);

        Map<String, Object> request = Map.of(
                "variables", Map.of()
        );

        given().when()
                .contentType(CT_JSON)
                .pathParam("groupId", group)
                .pathParam("artifactId", artifactId)
                .pathParam("versionExpression", "branch=latest")
                .body(request)
                .post("/registry/v3/groups/{groupId}/artifacts/{artifactId}/versions/{versionExpression}/render")
                .then()
                .statusCode(400);
    }

    @Test
    public void testRenderRejectsDisabledVersion() throws Exception {
        String groupId = "PromptRenderTest_testRenderRejectsDisabledVersion";
        String artifactId = generateArtifactId();
        String promptContent = "{\"templateId\":\"t\",\"template\":\"Hello {{name}}\","
                + "\"variables\":[{\"name\":\"name\",\"type\":\"string\"}]}";
        createArtifact(groupId, artifactId, ArtifactType.PROMPT_TEMPLATE, promptContent,
                ContentTypes.APPLICATION_JSON);

        VersionMetaData amd = clientV3.groups().byGroupId(groupId).artifacts().byArtifactId(artifactId)
                .versions().byVersionExpression("branch=latest").get();

        WrappedVersionState vs = new WrappedVersionState();
        vs.setState(VersionState.DISABLED);
        clientV3.groups().byGroupId(groupId).artifacts().byArtifactId(artifactId).versions()
                .byVersionExpression(amd.getVersion()).state().put(vs);

        RenderPromptRequest body = new RenderPromptRequest();
        body.setVariables(new RenderPromptRequestVariables());

        var exception = assertThrows(ProblemDetails.class, () -> {
            clientV3.groups().byGroupId(groupId).artifacts().byArtifactId(artifactId).versions()
                    .byVersionExpression(amd.getVersion()).render().post(body);
        });
        Assertions.assertEquals(404, exception.getStatus());
        Assertions.assertEquals("VersionNotFoundException", exception.getName());
    }
}
